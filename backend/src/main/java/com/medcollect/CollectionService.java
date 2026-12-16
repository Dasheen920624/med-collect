package com.medcollect;

import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
class CollectionService {
    static final int MAX_TARGETS = 100;
    private static final Logger log = LoggerFactory.getLogger(CollectionService.class);
    private record Target(String url, Source source) {}
    private record MaterialKind(String id,String name) {}
    private static class Counts {
        int added, duplicate, failed, metadata, candidates, filtered;
        long renewAt;
        int total() { return added + duplicate + failed + metadata + candidates; }
    }
    private final Store store;
    private final MaterialService materials;
    private final DocumentReader reader;
    private final Acquisition acquisition;
    private final AppSettings settings;
    private final TransactionTemplate transactions;
    private final Executor workers;

    CollectionService(Store store, MaterialService materials, DocumentReader reader, Acquisition acquisition,
                      AppSettings settings, TransactionTemplate transactions, @Qualifier("workExecutor") Executor workers) {
        this.store = store;
        this.materials = materials;
        this.reader = reader;
        this.acquisition = acquisition;
        this.settings = settings;
        this.transactions = transactions;
        this.workers = workers;
    }

    record SourceRow(String id, String name, String url, String note, boolean enabled, long createdAt,
                     AccessState accessState, Long archivedAt, String archivedBy, long taskCount,
                     boolean historicalReference, String createdBy, String updatedBy, Long updatedAt) {
        boolean referenced() { return taskCount > 0 || historicalReference; }
    }
    record SourceChoice(String id, String name, String url, boolean enabled, AccessState accessState, Long archivedAt) {}
    private static final String SOURCE_CHOICES = "SELECT id,name,url,enabled,access_state,archived_at FROM mc_source";
    private static final String SOURCE_COLUMNS = """
            s.*, (SELECT COUNT(*) FROM mc_task t WHERE t.source_id = s.id OR EXISTS
              (SELECT 1 FROM mc_task_source ts WHERE ts.task_id = t.id AND ts.source_id = s.id)) task_count,
            CASE WHEN EXISTS (SELECT 1 FROM mc_run_result r WHERE r.source_id=s.id)
              OR EXISTS (SELECT 1 FROM mc_material m WHERE m.source_name=s.name OR m.source_url=s.url OR m.fetched_url=s.url)
              OR EXISTS (SELECT 1 FROM mc_run_result r WHERE r.source_id IS NULL AND r.url=s.url)
              OR EXISTS (SELECT 1 FROM mc_event h WHERE h.entity_type='SOURCE' AND h.entity_id=s.id AND
                (h.action IN ('SOURCE_UNLINKED','SOURCE_HISTORY_RETAINED') OR
                 (h.action IN ('CREATED','UPDATED') AND (EXISTS
                    (SELECT 1 FROM mc_material m WHERE m.source_url=h.note OR m.fetched_url=h.note)
                    OR EXISTS (SELECT 1 FROM mc_run_result r WHERE r.source_id IS NULL AND r.url=h.note)))))
              THEN 1 ELSE 0 END historical_reference,
            (SELECT e.actor FROM mc_event e WHERE e.entity_type = 'SOURCE' AND e.entity_id = s.id AND e.action = 'CREATED'
              ORDER BY e.occurred_at, e.id FETCH FIRST 1 ROW ONLY) created_by,
            (SELECT e.actor FROM mc_event e WHERE e.entity_type = 'SOURCE' AND e.entity_id = s.id AND e.action IN ('UPDATED','SOURCE_ARCHIVED')
              ORDER BY e.occurred_at DESC, e.id DESC FETCH FIRST 1 ROW ONLY) updated_by,
            (SELECT MAX(e.occurred_at) FROM mc_event e WHERE e.entity_type = 'SOURCE' AND e.entity_id = s.id
              AND e.action IN ('UPDATED','SOURCE_ARCHIVED')) updated_at
            """;

    List<SourceRow> sources(boolean archived) {
        return store.db().sql("SELECT "+SOURCE_COLUMNS+sourceList(archived)+" ORDER BY s.created_at DESC,s.id").query(SourceRow.class).list();
    }

    Page<SourceRow> sourcePage(String query, boolean archived, int page, int size) {
        String from = sourceList(archived);
        var params = new java.util.HashMap<String,Object>();
        if (!trim(query).isBlank()) {
            from += " AND (INSTR(LOWER(s.name),:q)>0 OR INSTR(LOWER(s.url),:q)>0 OR INSTR(LOWER(s.note),:q)>0)";
            params.put("q",query.strip().toLowerCase(java.util.Locale.ROOT));
        }
        return store.page(SOURCE_COLUMNS,from,"s.created_at DESC,s.id",params,page,size,SourceRow.class);
    }

    private String sourceList(boolean archived) {
        return " FROM mc_source s WHERE s.archived_at " + (archived ? "IS NOT NULL" : "IS NULL");
    }

    SourceRow sourceDetails(String id) {
        return store.db().sql("SELECT "+SOURCE_COLUMNS+" FROM mc_source s WHERE s.id=:id").param("id",id)
                .query(SourceRow.class).optional().orElseThrow(() -> missing("采集来源不存在"));
    }

    List<SourceChoice> sourceChoices() {
        return store.db().sql(SOURCE_CHOICES+" WHERE archived_at IS NULL ORDER BY created_at DESC,id").query(SourceChoice.class).list();
    }

    @Transactional
    Source saveSource(String id, SourceInput input, String actor) {
        boolean creating = id == null;
        String sourceId = creating ? id() : id;
        Source previous = creating ? null : store.lockSource(sourceId);
        if (previous != null) requireUnarchived(previous);
        String url = httpUri(input.url()).toString();
        if (url.length() > 1000) throw bad("资料地址超过 1000 字符");
        AccessState access = input.accessState() == null
                ? creating ? AccessState.PUBLIC : previous.accessState()
                : input.accessState();
        if (previous != null && (!previous.name().equals(input.name().strip()) || !previous.url().equals(url))
                && sourceDetails(sourceId).historicalReference()) {
            store.event("SOURCE",sourceId,"SOURCE_HISTORY_RETAINED",actor,previous.name());
        }
        var params = new MapSqlParameterSource().addValue("id", sourceId).addValue("name", input.name().strip())
                .addValue("url", url).addValue("note", trim(input.note()), Types.VARCHAR)
                .addValue("enabled", input.enabled() ? 1 : 0).addValue("now", store.now())
                .addValue("access", access.name());
        String statement = creating ? """
                INSERT INTO mc_source (id, name, url, note, enabled, created_at, access_state)
                VALUES (:id, :name, :url, :note, :enabled, :now, :access)
                """ : """
                UPDATE mc_source SET name = :name, url = :url, note = :note, enabled = :enabled, access_state = :access
                WHERE id = :id
                """;
        changed(store.db().sql(statement).paramSource(params).update());
        store.event("SOURCE", sourceId, creating ? "CREATED" : "UPDATED", actor, url);
        return store.source(sourceId);
    }

    @Transactional
    void enableSource(String id, boolean enabled, String actor) {
        requireUnarchived(store.lockSource(id));
        int changed = store.db().sql("UPDATE mc_source SET enabled = :enabled WHERE id = :id AND enabled <> :enabled")
                .param("enabled", enabled ? 1 : 0).param("id", id).update();
        if (changed > 0) store.event("SOURCE", id, "UPDATED", actor, enabled ? "启用来源" : "停用来源");
    }

    @Transactional
    void archiveSource(String id, String actor) {
        Source source = store.lockSource(id);
        if (source.archivedAt() != null) return;
        requireDisabled(source);
        if (!sourceDetails(id).referenced()) throw conflict("此来源未被引用，可直接移除");
        changed(store.db().sql("UPDATE mc_source SET archived_at=:now,archived_by=:actor WHERE id=:id")
                .param("now",store.now()).param("actor",actor).param("id",id).update());
        store.event("SOURCE",id,"SOURCE_ARCHIVED",actor,source.name());
    }

    @Transactional
    void removeSource(String id, String actor) {
        Source source = store.lockSource(id);
        requireDisabled(source);
        if (sourceDetails(id).referenced()) throw conflict("此来源有关联任务、候选结果或历史记录，请归档");
        changed(store.db().sql("DELETE FROM mc_source WHERE id=:id AND enabled=0").param("id",id).update());
        store.event("SOURCE",id,"SOURCE_REMOVED",actor,source.name()+" · "+source.url());
    }

    private void requireDisabled(Source source) {
        if (source.enabled()) throw conflict("请先停用资料来源");
    }

    private void requireUnarchived(Source source) {
        if (source.archivedAt() != null) throw conflict("资料来源已归档，仅供查阅历史记录");
    }

    Page<TaskSummary> tasks(String query, Mode mode, String sourceId, Boolean enabled, String state, Long fromTime,
                            Long untilTime, String subjectId, int page, int size) {
        var params = new HashMap<String, Object>();
        String from = "FROM mc_task t WHERE 1=1";
        if (!trim(query).isBlank()) {
            from += " AND (INSTR(LOWER(t.name), :q) > 0 OR INSTR(LOWER(t.query_text), :q) > 0)";
            params.put("q", query.strip().toLowerCase(Locale.ROOT));
        }
        if (mode != null) {
            from += " AND t.collection_mode = :mode";
            params.put("mode", mode.name());
        }
        if (!trim(sourceId).isBlank()) {
            from += " AND (t.source_id = :source OR EXISTS (SELECT 1 FROM mc_task_source s"
                    + " WHERE s.task_id = t.id AND s.source_id = :source))";
            params.put("source", sourceId);
        }
        if (enabled != null) {
            from += " AND t.enabled = :enabled";
            params.put("enabled", enabled ? 1 : 0);
        }
        from += Classifications.taskScope(subjectId, params);
        if (!trim(state).isBlank()) {
            from += " AND COALESCE((SELECT r.status FROM mc_run r WHERE r.task_id = t.id"
                    + " ORDER BY r.started_at DESC, r.id DESC FETCH FIRST 1 ROW ONLY), 'WAITING') = :state";
            params.put("state", state);
        }
        if (fromTime != null) { from += " AND t.created_at >= :fromTime"; params.put("fromTime", fromTime); }
        if (untilTime != null) { from += " AND t.created_at < :untilTime"; params.put("untilTime", untilTime); }
        Page<Task> result = store.page("t.*", from, "t.created_at DESC, t.id", params, page, size, Task.class);
        var recent = new HashMap<String, RunOverview>();
        if (!result.rows().isEmpty()) {
            store.db().sql("""
                    SELECT r.task_id, r.id, r.status, r.new_count, r.duplicate_count, r.failure_count, r.metadata_count,
                      (SELECT COUNT(*) FROM mc_run_result p WHERE p.run_id = r.id AND p.status = 'CANDIDATE') candidate_count
                    FROM (SELECT x.*, ROW_NUMBER() OVER(PARTITION BY task_id ORDER BY started_at DESC, id DESC) rn
                      FROM mc_run x WHERE x.task_id IN (:ids)) r WHERE r.rn = 1
                    """).param("ids", result.rows().stream().map(Task::id).toList()).query(RunOverview.class).list()
                    .forEach(run -> recent.put(run.taskId(), run));
        }
        return new Page<>(result.rows().stream().map(t -> new TaskSummary(t, recent.get(t.id()))).toList(),
                result.total(), result.page(), result.size());
    }

    List<String> taskSourceIds(String id) {
        return store.db().sql("SELECT source_id FROM mc_task_source WHERE task_id = :id ORDER BY item_order")
                .param("id", id).query(String.class).list();
    }

    private LinkedHashSet<String> sourceKeys(List<String> sourceIds, String primaryId) {
        var ids = new LinkedHashSet<>(sourceIds);
        if (primaryId != null) ids.add(primaryId);
        return ids;
    }

    List<SourceChoice> linkedSources(Task task, List<String> sourceIds) {
        var ids = sourceKeys(sourceIds,task.sourceId());
        if (ids.isEmpty()) return List.of();
        var choices = new HashMap<String,SourceChoice>();
        store.db().sql(SOURCE_CHOICES+" WHERE id IN (:ids)").param("ids",ids).query(SourceChoice.class).list()
                .forEach(choice -> choices.put(choice.id(),choice));
        return ids.stream().filter(choices::containsKey).map(choices::get).toList();
    }

    List<String> taskUrls(String id) {
        return store.db().sql("SELECT capture_url FROM mc_task_url WHERE task_id = :id ORDER BY item_order")
                .param("id", id).query(String.class).list();
    }

    List<String> materialTypes(String id) {
        return store.db().sql("SELECT class_id FROM mc_task_material_type WHERE task_id=:id ORDER BY class_id").param("id",id).query(String.class).list();
    }

    String checkTarget(String url, String sourceId, CaptureMode mode) {
        boolean useSource = !trim(sourceId).isEmpty();
        boolean useAddress = !trim(url).isEmpty();
        if (useSource == useAddress) throw bad("请选择一个来源或输入一个资料网址");
        Source source = useSource ? store.source(sourceId) : null;
        available(source);
        try {
            var candidates = acquisition.fromUrl(mode, useSource ? source.url() : url);
            if (mode == CaptureMode.LINKS) {
                long count = candidates.stream().filter(row -> CaptureQuality.linkIssue(row.title(), row.url()) == null).count();
                if (count == 0) throw bad("栏目未发现可采集的站内资料链接");
                return "已读取栏目，发现 " + count + " 个候选链接。实际采集时逐条检查正文。";
            }
            var material = acquisition.acquire(candidates.getFirst(), source).material();
            String issue = CaptureQuality.pageIssue(material, false);
            if (issue != null) throw bad(issue);
            return "服务器可读取 " + material.formatCode() + " 原件 · " + material.title();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, message(e), e);
        }
    }

    @Transactional
    Task saveTask(String id, TaskInput input, String actor) {
        boolean creating = id == null;
        String taskId = creating ? id() : id;
        Task previous = creating ? null : store.task(id);
        boolean namedTargets = input.sourceIds() != null || input.urls() != null;
        List<String> sourceIds = input.sourceIds() == null ? List.of() : input.sourceIds().stream().distinct().toList();
        List<String> urls = input.urls() == null ? List.of() : input.urls().stream().map(u -> httpUri(u).toString())
                .distinct().toList();
        String sourceId = namedTargets ? sourceIds.stream().findFirst().orElse(null) :
                trim(input.sourceId()).isBlank() ? null : input.sourceId();
        if (sourceIds.size() + urls.size() > MAX_TARGETS) throw bad("单个任务最多配置 " + MAX_TARGETS + " 个采集目标");
        if (urls.stream().anyMatch(u -> u.length() > 1000)) throw bad("资料地址超过 1000 字符");
        if (input.mode() != Mode.URL && !urls.isEmpty()) throw bad("仅指定网址任务支持额外采集地址");
        String query = trim(input.queryText());
        if (input.mode() == Mode.URL) {
            if (namedTargets) query = urls.stream().findFirst().orElse("");
            if (query.isBlank() && sourceId == null) throw bad("请输入采集网址或选择资料来源");
            if (!query.isBlank()) query = httpUri(query).toString();
            if (query.length() > 1000) throw bad("资料地址超过 1000 字符");
        } else if (input.mode() == Mode.BUSINESS) {
            if (!query.matches("[A-Za-z0-9_-]{1,80}/[A-Za-z0-9_-]{1,80}") || sourceId!=null || !sourceIds.isEmpty()
                    || input.captureMode()!=CaptureMode.SINGLE || input.resultLimit()!=1) throw bad("请从业务文献选择来源记录");
        } else if (input.mode() == Mode.UPLOAD) {
            if (sourceIds.size() > 1) throw bad("手工上传请选择一个资料来源");
        } else {
            requireText(query, "请输入检索关键词");
            if (input.mode() == Mode.WEB && trim(settings.searxUrl()).isBlank()) {
                throw bad("服务端尚未配置全网检索");
            }
            if (input.mode() == Mode.EUROPE_PMC && sourceId != null) throw bad("文献检索的资料来源为 Europe PMC");
        }
        if (input.selectResults() && input.mode() != Mode.WEB) throw bad("仅全网搜索支持选择结果后采集");
        if (input.resultLimit()==0 && input.mode()!=Mode.URL) throw bad("不限数量适用于指定网址或栏目下载");
        var previousSources = previous == null ? new LinkedHashSet<String>() : sourceKeys(taskSourceIds(id),previous.sourceId());
        var selectedSources = sourceKeys(sourceIds,sourceId);
        var affectedSources = new LinkedHashSet<>(previousSources);
        affectedSources.addAll(selectedSources);
        for (String key : affectedSources.stream().sorted().toList()) {
            Source source = store.lockSource(key);
            if (!previousSources.contains(key)) requireUnarchived(source);
        }
        long now = store.now();
        var schedule = CaptureSchedule.of(input);
        Long next = schedule.afterSave(previous, input.enabled(), now);
        var params = new MapSqlParameterSource().addValue("id", taskId).addValue("name", input.name().strip())
                .addValue("mode", input.mode().name()).addValue("query", query, Types.VARCHAR)
                .addValue("source", sourceId, Types.VARCHAR)
                .addValue("capture", input.captureMode().name()).addValue("limit", input.resultLimit())
                .addValue("interval", schedule.minutes()).addValue("enabled", input.enabled() ? 1 : 0)
                .addValue("now", now).addValue("actor", actor).addValue("next", next, Types.NUMERIC)
                .addValue("schedule", schedule.mode().name()).addValue("at", schedule.at(), Types.NUMERIC)
                .addValue("daily", schedule.dailyTime(), Types.VARCHAR).addValue("select", input.selectResults() ? 1 : 0)
                .addValue("revision", input.revision(), Types.NUMERIC);
        String statement = creating ? """
                INSERT INTO mc_task (id, name, collection_mode, query_text, source_id, capture_mode, result_limit,
                  interval_minutes, next_run_at, enabled, created_by, created_at, revision,
                  schedule_mode, schedule_at, daily_time, select_results)
                VALUES (:id, :name, :mode, :query, :source, :capture, :limit, :interval, :next, :enabled, :actor, :now, 1,
                  :schedule, :at, :daily, :select)
                """ : """
                UPDATE mc_task SET name = :name, collection_mode = :mode, query_text = :query, source_id = :source, capture_mode = :capture,
                  result_limit = :limit, interval_minutes = :interval, next_run_at = :next, enabled = :enabled,
                  schedule_mode = :schedule, schedule_at = :at, daily_time = :daily, select_results = :select, revision = revision + 1
                WHERE id = :id AND revision = :revision AND (lease_until IS NULL OR lease_until < :now)
                """;
        changed(store.db().sql(statement).paramSource(params).update());
        saveTargets(taskId, sourceIds, urls);
        previousSources.removeAll(selectedSources);
        for (String key : previousSources) {
            store.event("SOURCE",key,"SOURCE_UNLINKED",actor,previous.name()+"（"+taskId+"）");
        }
        if (input.materialTypeIds()!=null) {
            store.db().sql("DELETE FROM mc_task_material_type WHERE task_id=:task").param("task",taskId).update();
            for (String type : input.materialTypeIds().stream().distinct().toList()) {
                int saved=store.db().sql("INSERT INTO mc_task_material_type (task_id,class_id) SELECT :task,id FROM mc_classification WHERE id=:type AND group_code='MATERIAL' AND enabled=1")
                        .param("task",taskId).param("type",type).update();
                if (saved!=1) throw bad("请选择启用的资料类型");
            }
        }
        store.event("TASK", taskId, creating ? "CREATED" : "UPDATED", actor, query);
        return store.task(taskId);
    }

    private void saveTargets(String task, List<String> sources, List<String> urls) {
        store.db().sql("DELETE FROM mc_task_source WHERE task_id = :id").param("id", task).update();
        store.db().sql("DELETE FROM mc_task_url WHERE task_id = :id").param("id", task).update();
        for (int i = 0; i < sources.size(); i++) {
            store.db().sql("INSERT INTO mc_task_source (task_id, source_id, item_order) VALUES (:id, :source, :pos)")
                    .params(Map.of("id", task, "source", sources.get(i), "pos", i)).update();
        }
        for (int i = 0; i < urls.size(); i++) {
            store.db().sql("INSERT INTO mc_task_url (task_id, item_order, capture_url) VALUES (:id, :pos, :url)")
                    .params(Map.of("id", task, "pos", i, "url", urls.get(i))).update();
        }
    }

    Page<Run> runs(String taskId, int page, int size) {
        return taskId == null ? store.page("*", "FROM mc_run", "started_at DESC, id", Map.of(), page, size, Run.class)
                : store.page("*", "FROM mc_run WHERE task_id = :task", "started_at DESC, id",
                        Map.of("task", taskId), page, size, Run.class);
    }

    List<RunResult> results(String runId) {
        store.run(runId);
        return store.db().sql("""
                SELECT r.*, m.archived_at, m.merged_into_id FROM mc_run_result r LEFT JOIN mc_material m ON m.id=r.material_id
                WHERE r.run_id=:id ORDER BY r.title, r.id
                """)
                .param("id", runId).query(RunResult.class).list();
    }

    Run start(String taskId, String actor) {
        Run run = enqueue(taskId, actor, false, null, List.of());
        if (run == null) throw conflict("该任务正在执行");
        return run;
    }

    Run captureResults(String searchId, CandidateSelection input, String actor) {
        Run search = store.run(searchId);
        if (search.status() == RunStatus.RUNNING) throw conflict("请等待搜索结束");
        var ids = new HashSet<>(input.resultIds());
        var selected = results(searchId).stream()
                .filter(row -> "CANDIDATE".equals(row.status()) && ids.contains(row.id())).toList();
        if (selected.size() != ids.size()) throw bad("请选择本次执行中待采集的搜索结果");
        Run run = enqueue(search.taskId(), actor, false, searchId, selected);
        if (run == null) throw conflict("该任务正在执行");
        return run;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 5000)
    void schedule() {
        if (!settings.schedulingEnabled()) return;
        long now = store.now();
        store.db().sql("""
                UPDATE mc_run r SET status = 'FAILED', finished_at = :now,
                  failure_count = 1, note = '执行租约已过期，任务可重新执行'
                WHERE r.status = 'RUNNING' AND NOT EXISTS (
                    SELECT 1 FROM mc_task t WHERE t.id = r.task_id AND t.lease_token = r.id AND t.lease_until >= :now)
                """).param("now", now).update();
        List<String> due = store.db().sql("""
                SELECT id FROM mc_task WHERE enabled = 1 AND collection_mode <> 'UPLOAD' AND next_run_at <= :now
                AND (lease_until IS NULL OR lease_until < :now)
                ORDER BY next_run_at FETCH FIRST 6 ROWS ONLY
                """).param("now", now).query(String.class).list();
        for (String id : due) {
            try {
                enqueue(id, "scheduler", true, null, List.of());
            } catch (RuntimeException e) {
                log.warn("Scheduled acquisition could not be queued for task {}", id, e);
            }
        }
    }

    private Run enqueue(String taskId, String actor, boolean scheduled, String parentRun, List<RunResult> selected) {
        Run run = claim(taskId, actor, scheduled, false, parentRun);
        if (run == null) return null;
        try {
            workers.execute(() -> execute(run, selected));
        } catch (org.springframework.core.task.TaskRejectedException e) {
            finish(run, 0, 0, 1, "当前执行队列已满", RunStatus.FAILED);
            return store.run(run.id());
        }
        return run;
    }

    private Run claim(String taskId, String actor, boolean scheduled, boolean uploading, String parentRun) {
        return transactions.execute(tx -> {
            Task task = store.task(taskId);
            if ((task.collectionMode() == Mode.UPLOAD) != uploading) {
                throw bad(uploading ? "请选择手工上传类型的任务" : "手工上传任务请选择原件文件");
            }
            String runId = id();
            long now = store.now();
            Long next = scheduled ? CaptureSchedule.afterScheduledRun(task, now) : task.nextRunAt();
            String condition = scheduled ? " AND enabled = 1 AND next_run_at <= :now" : "";
            int updated = store.db().sql("""
                    UPDATE mc_task SET lease_token = :token, lease_until = :lease, next_run_at = :next, last_run_at = :now
                    WHERE id = :id AND revision = :revision AND (lease_until IS NULL OR lease_until < :now)
                    """ + condition).param("id", taskId).param("token", runId)
                    .param("lease", now + Duration.ofMinutes(90).toMillis())
                    .param("now", now).param("next", next, Types.NUMERIC).param("revision", task.revision()).update();
            if (updated == 0) return null;
            store.db().sql("""
                    UPDATE mc_run SET status = 'FAILED', finished_at = :now, note = '执行中断，任务可重新执行'
                    WHERE task_id = :id AND status = 'RUNNING'
                    """).param("id", taskId).param("now", now).update();
            store.db().sql("""
                    INSERT INTO mc_run (id, task_id, status, started_at, actor, parent_run_id)
                    VALUES (:id, :task, 'RUNNING', :now, :actor, :parent)
                    """).params(Map.of("id", runId, "task", taskId, "now", now, "actor", actor))
                    .param("parent", parentRun, Types.VARCHAR).update();
            return store.run(runId);
        });
    }

    private void execute(Run run, List<RunResult> selected) {
        var counts = new Counts();
        String note = null;
        try {
            var types = store.db().sql("SELECT c.id,c.name FROM mc_classification c JOIN mc_task_material_type f ON f.class_id=c.id WHERE f.task_id=:id")
                    .param("id",run.taskId()).query(MaterialKind.class).list();
            if (selected.isEmpty()) discover(run, counts, types);
            else for (RunResult row : selected) {
                var candidate = new Acquisition.Candidate(row.title(), row.url(), null);
                Source source = row.sourceId() == null ? null : store.source(row.sourceId());
                renewLease(run,counts);
                acquire(run, candidate, source, counts, types, false);
            }
            if (counts.total() == 0) note = counts.filtered == 0 ? "没有匹配的检索结果" : "没有原文入库";
            if (counts.candidates > 0) note = "搜索完成，选择结果后采集";
        } catch (Exception e) {
            counts.failed++;
            note = message(e);
            if (!(e instanceof IOException || e instanceof ResponseStatusException)) {
                log.warn("Acquisition run {} failed", run.id(), e);
            }
        }
        RunStatus status = counts.failed == 0 ? RunStatus.SUCCEEDED
                : counts.total() == counts.failed ? RunStatus.FAILED : RunStatus.PARTIAL;
        if (counts.filtered > 0) note = (note == null ? "" : note + " · ") + "已过滤 " + counts.filtered + " 条";
        finish(run, counts.added, counts.duplicate, counts.failed, counts.metadata, note, status);
    }

    private void renewLease(Run run, Counts counts) {
        long now=store.now();
        if (counts.renewAt>now) return;
        changed(store.db().sql("UPDATE mc_task SET lease_until=:until WHERE id=:id AND lease_token=:run")
                .param("until",now+Duration.ofMinutes(90).toMillis()).param("id",run.taskId()).param("run",run.id()).update());
        counts.renewAt=now+Duration.ofMinutes(1).toMillis();
    }

    private void discover(Run run, Counts counts, List<MaterialKind> types) {
        Task task = store.task(run.taskId());
        boolean screenLinks = task.collectionMode() == Mode.WEB
                || (task.collectionMode() == Mode.URL && task.captureMode() == CaptureMode.LINKS);
        var seen = new HashSet<String>();
        for (Target target : targets(task)) {
            if (task.resultLimit()>0 && counts.added + counts.candidates >= task.resultLimit()) break;
            try {
                available(target.source());
                renewLease(run,counts);
                for (var candidate : acquisition.discover(task, target.source(), target.url(),types.stream().map(MaterialKind::name).toList())) {
                    if (task.resultLimit()>0 && counts.added + counts.candidates >= task.resultLimit()) break;
                    if (!seen.add(candidate.url())) continue;
                    renewLease(run,counts);
                    String excluded = screenLinks ? CaptureQuality.linkIssue(candidate.title(), candidate.url()) : null;
                    String sourceId = target.source() == null ? null : target.source().id();
                    if (excluded != null) {
                        filtered(run, counts, candidate.title(), candidate.url(), excluded, sourceId);
                    } else if (task.selectResults()) {
                        materials.result(run.id(), null, candidate.title(), candidate.url(), "CANDIDATE", null,
                                sourceId);
                        counts.candidates++;
                    } else {
                        acquire(run, candidate, target.source(), counts, types, screenLinks);
                    }
                }
            } catch (IOException | ResponseStatusException e) {
                counts.failed++;
                materials.result(run.id(), null, target.source() == null ? null : target.source().name(),
                        target.url(), "FAILED", message(e), target.source() == null ? null : target.source().id());
            }
        }
    }

    private void acquire(Run run, Acquisition.Candidate candidate, Source source, Counts counts, List<MaterialKind> types,
                         boolean screenAutomaticPage) {
        String sourceId = source == null ? null : source.id();
        try {
            available(source);
            var captured = acquisition.acquire(candidate, source);
            var material=captured.material();
            if (candidate.article() == null && candidate.businessRef() == null) {
                String excluded = CaptureQuality.pageIssue(material, screenAutomaticPage);
                if (excluded != null) {
                    filtered(run, counts, material.title(), candidate.url(), excluded, sourceId);
                    return;
                }
            }
            String selectedType=null;
            if (!types.isEmpty()) {
                String inferred=MaterialService.inferredType(material.title(),material.externalRef(),material.sourceUrl());
                selectedType=types.stream().filter(t -> t.id().equals(inferred) || trim(material.title()).contains(t.name()))
                        .map(MaterialKind::id).findFirst().orElse(null);
                if (selectedType==null) {
                    filtered(run, counts, material.title(), candidate.url(), "资料类型与所选范围不符", sourceId);
                    return;
                }
            }
            var registered = materials.register(material, run.actor(), run.id(), captured.note(), selectedType, sourceId);
            if (registered.duplicate()) counts.duplicate++;
            else if ("METADATA".equals(captured.material().formatCode())) counts.metadata++;
            else counts.added++;
        } catch (IOException | ResponseStatusException e) {
            counts.failed++;
            materials.result(run.id(), null, candidate.title(), candidate.url(), "FAILED", message(e), sourceId);
        }
    }

    private void filtered(Run run, Counts counts, String title, String url, String reason, String sourceId) {
        materials.result(run.id(), null, title, url, "FILTERED", reason, sourceId);
        counts.filtered++;
    }

    private List<Target> targets(Task task) {
        var sources = taskSourceIds(task.id()).stream().map(store::source).toList();
        var urls = taskUrls(task.id());
        var targets = new ArrayList<Target>();
        sources.forEach(source -> targets.add(new Target(source.url(), source)));
        urls.forEach(url -> targets.add(new Target(url, null)));
        if (targets.isEmpty()) {
            Source source = task.sourceId() == null ? null : store.source(task.sourceId());
            String url = source == null ? null : source.url();
            targets.add(new Target(task.collectionMode() == Mode.URL ? DocumentReader.withDefault(task.queryText(), url) : url, source));
        }
        return targets;
    }

    Registration upload(MultipartFile file, String title, String sourceUrl, String taskId, String materialTypeId, String actor) throws IOException {
        if (file.isEmpty()) throw bad("原件文件为空，请重新选择");
        boolean pdf;
        try (var input = file.getInputStream()) {
            pdf = "%PDF-".equals(new String(input.readNBytes(5), StandardCharsets.US_ASCII));
        }
        if (file.getSize() > (pdf ? DocumentReader.MAX_PDF_BYTES : DocumentReader.MAX_BYTES)) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, pdf ? "单份 PDF 最大 100 MB" : "此格式的单份原件最大 20 MB");
        }
        String url = trim(sourceUrl).isBlank() ? null : httpUri(sourceUrl).toString();
        if (url != null && url.length() > 1000) throw bad("资料地址超过 1000 字符");
        String id = trim(taskId).isBlank() ? null : taskId;
        Run run = id == null ? null : claim(id, actor, false, true, null);
        if (id != null && run == null) throw conflict("该任务正在处理一份原件");
        Path stagedPdf = null;
        try {
            Source source = run == null ? null : sourceFor(store.task(run.taskId()));
            if (url == null && source != null) url = source.url();
            String sourceName = source == null ? "手工上传" : source.name();
            Acquired material;
            if (pdf) {
                stagedPdf = Files.createTempFile("medcollect-pdf-", ".pdf");
                file.transferTo(stagedPdf);
                material = reader.readUploadedPdf(stagedPdf, file.getOriginalFilename(), url, sourceName, title);
            } else {
                material = reader.read(file.getBytes(), file.getOriginalFilename(), file.getContentType(), url, null, sourceName, title);
            }
            Registration registration = materials.register(material, actor, run == null ? null : run.id(), null, materialTypeId,
                    source == null ? null : source.id());
            if (run != null) finish(run, registration.duplicate() ? 0 : 1, registration.duplicate() ? 1 : 0,
                    0, null, RunStatus.SUCCEEDED);
            return registration;
        } catch (IOException | RuntimeException e) {
            if (run != null) finish(run, 0, 0, 1, message(e), RunStatus.FAILED);
            throw e;
        } finally {
            if (stagedPdf != null) {
                try { Files.deleteIfExists(stagedPdf); }
                catch (IOException e) { log.warn("Could not remove staged PDF", e); }
            }
        }
    }

    private Source sourceFor(Task task) {
        if (task.sourceId() == null) return null;
        Source source = store.source(task.sourceId());
        available(source);
        return source;
    }

    private void available(Source source) {
        if (source == null) return;
        requireUnarchived(source);
        if (!source.enabled()) throw conflict("任务关联的资料来源已停用");
        if (source.accessState() == AccessState.PENDING) throw conflict("该资料来源尚未授权");
    }

    private void finish(Run run, int added, int duplicate, int failed, String note, RunStatus status) {
        finish(run, added, duplicate, failed, 0, note, status);
    }

    private void finish(Run run, int added, int duplicate, int failed, int metadata, String note, RunStatus status) {
        transactions.executeWithoutResult(tx -> {
            long now = store.now();
            store.db().sql("""
                    UPDATE mc_run SET status = :status, finished_at = :now, new_count = :added,
                      duplicate_count = :duplicate, failure_count = :failed, metadata_count = :metadata, note = :note
                    WHERE id = :id AND status = 'RUNNING'
                    """).param("status", status.name()).param("now", now).param("added", added).param("duplicate", duplicate)
                    .param("failed", failed).param("metadata", metadata)
                    .param("note", limit(note, 1000), Types.VARCHAR).param("id", run.id()).update();
            store.db().sql("UPDATE mc_task SET lease_token = NULL, lease_until = NULL WHERE id = :id AND lease_token = :token")
                    .param("id", run.taskId()).param("token", run.id()).update();
            store.event("TASK", run.taskId(), status.name(), run.actor(), run.id());
        });
    }

    private String message(Exception exception) {
        if (exception instanceof ResponseStatusException e) return e.getReason();
        if (exception instanceof IOException e && e.getMessage() != null) return limit(e.getMessage(), 400);
        return "采集执行失败，请查看服务端日志";
    }
}
