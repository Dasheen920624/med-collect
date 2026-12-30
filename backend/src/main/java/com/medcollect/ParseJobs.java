package com.medcollect;

import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import com.medcollect.CollectionSettings.OutputLanguage;

import java.sql.Types;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class ParseJobs {
    private static final Logger log = LoggerFactory.getLogger(ParseJobs.class);
    private static final String INTERRUPTED = "解析中断或超时，可按原设置重试";
    private static final String COLUMNS = "id, material_id, state, started_at, queued_at, actor, request_json, parse_language";
    record Entry(@NotNull @Valid DraftInput draft, @NotBlank @Size(max = 400) String label) {}
    record Batch(@NotNull @Size(min = 1, max = 50) List<@NotNull @Valid Entry> entries) {}
    record Job(String id, String label, String state, long queuedAt, String actor, String resultId, String error,
               OutputLanguage parseLanguage) {}
    record Progress(String parseState, List<Job> jobs) {}
    private record Attempt(String id, String materialId, String state, long startedAt, long queuedAt,
                           String actor, String requestJson, OutputLanguage parseLanguage) {}
    private record Status(String id, String state, long startedAt, long queuedAt,
                          String actor, String requestJson, String resultId, String errorMessage, OutputLanguage parseLanguage) {}

    private final Store store;
    private final KnowledgeWorkflow workflow;
    private final MaterialService materials;
    private final ModelService model;
    private final CollectionSettings collectionSettings;
    private final TransactionTemplate transactions;
    private final Executor workers;
    private final Semaphore slots = new Semaphore(2);

    ParseJobs(Store store, KnowledgeWorkflow workflow, MaterialService materials, ModelService model, CollectionSettings collectionSettings,
              TransactionTemplate transactions, @Qualifier("parseExecutor") Executor workers) {
        this.store = store;
        this.workflow = workflow;
        this.materials = materials;
        this.model = model;
        this.collectionSettings = collectionSettings;
        this.transactions = transactions;
        this.workers = workers;
    }

    List<Job> list(String materialId) {
        long since = since();
        return store.db().sql("""
                SELECT p.id, p.state, p.started_at, p.queued_at, p.actor, p.request_json, k.id result_id, p.error_message, p.parse_language
                FROM mc_parse_attempt p LEFT JOIN mc_knowledge k ON k.id=p.result_id
                WHERE p.material_id=:material AND p.queued_at IS NOT NULL
                ORDER BY CASE WHEN p.state='QUEUED' OR (p.state='RUNNING' AND p.started_at>:since) THEN 0 ELSE 1 END,
                    p.queued_at DESC, p.id FETCH FIRST 100 ROWS ONLY
                """).param("material", materialId).param("since", since).query(Status.class).list().stream()
                .map(row -> {
                    boolean expired = "RUNNING".equals(row.state()) && row.startedAt() <= since;
                    var input = entry(row.requestJson());
                    return new Job(row.id(), input.label(), expired ? "FAILED" : row.state(),
                            row.queuedAt(), row.actor(), row.resultId(), expired ? INTERRUPTED : row.errorMessage(),
                            input.draft().useAi() ? OutputLanguage.fromSaved(row.parseLanguage()) : null);
                }).toList();
    }

    Progress progress(String materialId) {
        store.material(materialId);
        return new Progress(materials.parseState(materialId), list(materialId));
    }

    Progress enqueue(String materialId, Batch batch, String actor) {
        var material = store.material(materialId);
        var language = collectionSettings.outputLanguage();
        var ids = new HashSet<>();
        var plans = batch.entries().stream().map(input -> {
            if (input.draft().requestId() == null || !ids.add(input.draft().requestId())) throw bad("请为每个解析项提供独立的请求编号");
            return workflow.prepareParse(material, input.draft(), language);
        }).toList();
        transactions.executeWithoutResult(tx -> {
            store.lockUnmergedMaterial(materialId);
            for (int i = 0; i < plans.size(); i++) queue(plans.get(i), batch.entries().get(i).label(), actor);
        });
        dispatch();
        return progress(materialId);
    }

    private void queue(KnowledgeWorkflow.ParsePlan plan, String label, String actor) {
        String materialId = plan.material().id();
        String id = plan.request().requestId().toString();
        var existing = attempt(id);
        if (existing != null) {
            if (!materialId.equals(existing.materialId()) || !plan.request().equals(entry(existing.requestJson()).draft())) {
                throw conflict("解析请求编号已用于其他原文或设置");
            }
            return;
        }
        var active = workflow.activeParse(plan);
        if (active != null) {
            if (active.queuedAt() == null) throw conflict("同一对象已有解析在运行，请稍后查看结果");
            if (plan.language() != null && plan.language() != OutputLanguage.fromSaved(active.parseLanguage())) {
                throw conflict("同一对象已有其他输出语言的解析任务，请在该任务结束后重新提交");
            }
            return;
        }
        long now = store.now();
        store.db().sql("""
                INSERT INTO mc_parse_attempt (id, material_id, state, started_at, queued_at, actor, request_json,
                    type_code, class_code, parse_target_key, parse_language)
                VALUES (:id,:material,'QUEUED',:now,:now,:actor,:request,:type,:category,:target,:language)
                """).param("id", id).param("material", materialId).param("now", now).param("actor", actor)
                .param("request", model.write(new Entry(plan.request(), label.strip())), Types.CLOB)
                .param("type", plan.request().typeCode()).param("category", plan.classKey(), Types.VARCHAR)
                .param("target", plan.targetKey(), Types.VARCHAR).param("language", plan.languageValue(), Types.VARCHAR).update();
    }

    Progress retry(String materialId, String id, String actor) {
        var original = attempt(id);
        if (original == null || !materialId.equals(original.materialId())) throw missing("解析任务不存在");
        var plan = workflow.prepareParse(store.material(materialId), entry(original.requestJson()).draft(), original.parseLanguage());
        transactions.executeWithoutResult(tx -> {
            store.lockUnmergedMaterial(materialId);
            if (workflow.activeParse(plan) != null) throw conflict("该解析对象已有任务在处理");
            int changed = store.db().sql("""
                    UPDATE mc_parse_attempt SET state='QUEUED', queued_at=:now, started_at=:now, finished_at=NULL,
                      actor=:actor, result_id=NULL, error_message=NULL
                    WHERE id=:id AND (state='FAILED' OR (state='RUNNING' AND started_at<=:since))
                    """).param("id", id).param("actor", actor).param("now", store.now()).param("since", since()).update();
            if (changed != 1) throw conflict("只有失败或超时的解析任务可以重试");
            store.event("MATERIAL", materialId, "PARSE_RETRIED", actor, id);
        });
        dispatch();
        return progress(materialId);
    }

    private Attempt attempt(String id) {
        return store.db().sql("SELECT " + COLUMNS + " FROM mc_parse_attempt WHERE id=:id AND queued_at IS NOT NULL")
                .param("id", id).query(Attempt.class).optional().orElse(null);
    }

    @Scheduled(initialDelay = 2000, fixedDelay = 3000)
    void dispatch() {
        if (!slots.tryAcquire()) return;
        try {
            workers.execute(() -> {
                try {
                    while (!Thread.currentThread().isInterrupted() && work()) {
                        // Keep processing saved jobs while a worker is available.
                    }
                } finally { slots.release(); }
            });
        } catch (TaskRejectedException e) {
            // The saved entries remain eligible when workers become available.
            slots.release();
        }
    }

    private boolean work() {
        var next = store.db().sql("SELECT " + COLUMNS + """
                 FROM mc_parse_attempt WHERE state='QUEUED'
                 ORDER BY queued_at, id FETCH FIRST 1 ROW ONLY
                """).query(Attempt.class).optional().orElse(null);
        if (next == null) return false;
        long started = store.now();
        int claimed = store.db().sql("""
                UPDATE mc_parse_attempt SET state='RUNNING', started_at=:started
                WHERE id=:id AND state='QUEUED' AND queued_at=:queued
                """).param("id", next.id()).param("started", started).param("queued", next.queuedAt()).update();
        if (claimed == 0) return true;
        try {
            workflow.runQueuedParse(next.materialId(), entry(next.requestJson()).draft(), next.parseLanguage(), next.actor(), result -> {
                int finished = store.db().sql("""
                        UPDATE mc_parse_attempt SET state='COMPLETED', finished_at=:now, result_id=:result
                        WHERE id=:id AND state='RUNNING' AND started_at=:started AND started_at>:since
                        """).param("id", next.id()).param("started", started).param("since", since())
                        .param("now", store.now()).param("result", result).update();
                if (finished != 1) throw conflict(INTERRUPTED);
            });
        } catch (ResponseStatusException e) {
            fail(next.id(), started, limit(e.getReason(), 600));
        } catch (CdssClient.RemoteFailure e) {
            fail(next.id(), started, "4.23 类别或字典查询失败，请恢复连接后重试");
        } catch (RuntimeException e) {
            log.warn("Parse job {} failed", next.id(), e);
            fail(next.id(), started, "解析失败，请重试或查看服务日志");
        }
        return true;
    }

    private void fail(String id, long started, String message) {
        store.db().sql("""
                UPDATE mc_parse_attempt SET state='FAILED', finished_at=:now, error_message=:error
                WHERE id=:id AND state='RUNNING' AND started_at=:started
                """).param("id", id).param("started", started).param("now", store.now())
                .param("error", message, Types.VARCHAR).update();
    }

    private long since() { return store.now() - MaterialService.PARSE_TIMEOUT; }
    private Entry entry(String value) { return model.read(value, Entry.class); }
}
