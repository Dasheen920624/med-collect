package com.medcollect;

import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.sql.Types;
import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Repository
class Store {
    private record OriginalStamp(long bytes, FileTime modified, FileTime created, Object key, String checksum) {}
    private final Map<Path, OriginalStamp> readableOriginals = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Path, OriginalStamp> eldest) { return size() > 64; }
    });
    private static final Logger log = LoggerFactory.getLogger(Store.class);
    private final Clock clock;
    private final JdbcClient db;
    private final OriginalFiles originals;

    Store(Clock clock, JdbcClient db, OriginalFiles originals) {
        this.clock = clock;
        this.db = db;
        this.originals = originals;
    }

    long now() { return clock.millis(); }
    JdbcClient db() { return db; }

    Source source(String id) {
        return find("mc_source", id, Source.class, "采集来源不存在");
    }

    Source lockSource(String id) {
        return db.sql("SELECT * FROM mc_source WHERE id = :id FOR UPDATE").param("id",id)
                .query(Source.class).optional().orElseThrow(() -> missing("采集来源不存在"));
    }

    Task task(String id) {
        return find("mc_task", id, Task.class, "采集任务不存在");
    }

    Run run(String id) {
        return find("mc_run", id, Run.class, "执行记录不存在");
    }

    Material material(String id) {
        return find("mc_material", id, Material.class, "原文资料不存在");
    }

    Material lockActiveMaterial(String id) {
        var material = db.sql("SELECT * FROM mc_material WHERE id = :id FOR UPDATE").param("id", id)
                .query(Material.class).optional().orElseThrow(() -> missing("原文资料不存在"));
        return requireActive(material);
    }

    Material requireActive(Material material) {
        if (material.archivedAt() != null) throw conflict("这份原文已移除，仅供查阅历史记录");
        return material;
    }

    Material lockUnmergedMaterial(String id) { return requireUnmerged(lockActiveMaterial(id)); }

    Material lockApprovalMaterial(String id) {
        var observed = material(id);
        if (observed.mergedIntoId() == null) {
            var locked = lockActiveMaterial(id);
            if (locked.mergedIntoId() != null) throw conflict("原文刚完成合并，请刷新后继续办理");
            return locked;
        }
        var locked = db.sql("SELECT * FROM mc_material WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids",List.of(id,observed.mergedIntoId())).query(Material.class).list();
        return requireActive(locked.stream().filter(row -> row.id().equals(id)).findFirst()
                .orElseThrow(() -> missing("原文资料不存在")));
    }

    Material requireUnmerged(Material material) {
        requireActive(material);
        if (material.mergedIntoId() != null) throw conflict("这份原文已并入其他原文，请在合并后的原文办理");
        return material;
    }

    boolean parseInProgress(String materialId) {
        return db.sql("SELECT COUNT(*) FROM mc_parse_attempt WHERE material_id=:material AND " + MaterialService.ACTIVE_PARSE)
                .param("material",materialId).param("activeSince",now() - MaterialService.PARSE_TIMEOUT)
                .query(Long.class).single() > 0;
    }

    String displayFileName(Material material) {
        String extension = switch (material.formatCode()) {
            case "METADATA" -> ".json";
            default -> "." + material.formatCode().toLowerCase(java.util.Locale.ROOT);
        };
        String name = material.title();
        if (!hasChinese(name)) {
            var titles = db.sql("""
                    SELECT title FROM mc_knowledge WHERE material_id=:id
                    ORDER BY CASE WHEN status IN ('APPROVED','SYNCED') THEN 0 ELSE 1 END, updated_at DESC, id
                    FETCH FIRST 20 ROWS ONLY
                    """).param("id", material.id()).query(String.class).list();
            name = titles.stream().filter(this::hasChinese).findFirst()
                    .orElseGet(() -> hasChinese(material.fileName()) ? material.fileName() : material.title());
        }
        String safe = trim(name).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
        if (safe.toLowerCase(java.util.Locale.ROOT).endsWith(extension)) safe = safe.substring(0, safe.length() - extension.length());
        safe = limit(safe, 100).replaceFirst("[ .]+$", "");
        if (safe.isBlank()) safe = "文献原件";
        if (safe.matches("(?i)CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) safe = "文献 " + safe;
        return safe + extension;
    }

    private boolean hasChinese(String text) {
        return trim(text).codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
    }

    Knowledge knowledge(String id) {
        return find("mc_knowledge", id, Knowledge.class, "知识稿件不存在");
    }

    private <T> T find(String table, String id, Class<T> type, String error) {
        return db.sql("SELECT * FROM " + table + " WHERE id = :id").param("id", id)
                .query(type).optional().orElseThrow(() -> missing(error));
    }

    Optional<String> existingMaterial(String fingerprint) {
        return db.sql("SELECT id FROM mc_material WHERE fingerprint = :fingerprint")
                .param("fingerprint", fingerprint).query(String.class).optional();
    }

    void saveOriginal(String materialId, Acquired input) {
        String path;
        try {
            path = originals.write(materialId, input.formatCode(), input.bytes(), input.file(),
                    "PDF".equals(input.formatCode()) ? null : input.rawText());
        } catch (IOException e) {
            log.error("Could not store original for material {}", materialId, e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "原件存储暂不可用", e);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try {
                    originals.discard(path);
                } catch (IOException e) {
                    log.warn("Could not remove files for rolled-back material {}", materialId, e);
                }
            }
        });
        db.sql("INSERT INTO mc_original (material_id, original_path) VALUES (:id, :path)")
                .param("id", materialId).param("path", path).update();
    }

    Path stagePdfUpload() throws IOException {
        return Files.createTempFile(originals.uploadDirectory(), "medcollect-pdf-", ".pdf");
    }

    Path verifiedOriginal(Material material) {
        return originalFile(material, false);
    }

    Path readableOriginal(Material material) {
        return originalFile(material, true);
    }

    private Path originalFile(Material material, boolean reuseCheck) {
        try {
            var path = originals.original(originalPath(material.id()));
            long max = material.pdf() ? DocumentReader.MAX_PDF_BYTES : DocumentReader.MAX_BYTES;
            var stamp = originalStamp(path, material);
            if (stamp.bytes() <= 0 || stamp.bytes() > max || stamp.bytes() != material.sizeBytes()) {
                throw new IOException("Original size differs from the material record");
            }
            if (reuseCheck && stamp.equals(readableOriginals.get(path))) return path;
            try (var input = Files.newInputStream(path)) {
                if (!sha(input, max).equalsIgnoreCase(material.sha256()) || !stamp.equals(originalStamp(path, material))) {
                    throw new IOException("Original checksum differs from the material record or the file changed during verification");
                }
            }
            readableOriginals.put(path, stamp);
            return path;
        } catch (IOException e) {
            log.error("Could not read original for material {}", material.id(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "原件文件暂不可读取", e);
        }
    }

    private OriginalStamp originalStamp(Path path, Material material) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class);
        return new OriginalStamp(attributes.size(), attributes.lastModifiedTime(), attributes.creationTime(),
                attributes.fileKey(), material.sha256());
    }

    String extractedText(Material material) {
        if (material.pdf()) return null;
        try {
            return originals.text(originalPath(material.id()));
        } catch (IOException e) {
            log.error("Could not read extracted text for material {}", material.id(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "原件提取文本暂不可读取", e);
        }
    }

    private String originalPath(String materialId) {
        return db.sql("SELECT original_path FROM mc_original WHERE material_id = :id")
                .param("id", materialId).query(String.class)
                .optional().orElseThrow(() -> missing("原件不存在"));
    }

    void event(String entity, String entityId, String action, String actor, String note) {
        db.sql("""
                INSERT INTO mc_event (id, entity_type, entity_id, action, actor, occurred_at, note)
                VALUES (:id, :type, :entity, :action, :actor, :now, :note)
                """).paramSource(new MapSqlParameterSource()
                .addValue("id", id()).addValue("type", entity).addValue("entity", entityId)
                .addValue("action", action).addValue("actor", actor).addValue("now", now())
                .addValue("note", limit(note, 1000), Types.VARCHAR)).update();
    }

    List<Event> events(String entity, String id) {
        return db.sql("""
                SELECT * FROM mc_event WHERE entity_type = :type AND entity_id = :id
                ORDER BY occurred_at DESC, id DESC
                """).params(Map.of("type", entity, "id", id)).query(Event.class).list();
    }

    <T> Page<T> page(String columns, String from, String order, Map<String, ?> filters,
                     int page, int size, Class<T> rowType) {
        int current = Math.clamp(page, 1, 10_000);
        int limit = Math.clamp(size, 1, 100);
        long total = db.sql("SELECT COUNT(*) " + from).params(filters).query(Long.class).single();
        long offset = (long) (current - 1) * limit;
        if (offset >= total) return new Page<>(List.of(), total, current, limit);
        List<T> rows = db.sql("SELECT " + columns + " " + from + " ORDER BY " + order
                        + " OFFSET :offset ROWS FETCH NEXT :limit ROWS ONLY")
                .params(filters).param("offset", offset).param("limit", limit)
                .query(rowType).list();
        return new Page<>(rows, total, current, limit);
    }

    Dashboard dashboard(String subjectId) {
        var params = new java.util.HashMap<String, Object>();
        String materials = "mc_material m WHERE m.archived_at IS NULL AND m.merged_into_id IS NULL" + Classifications.subjectScope("m.id", subjectId, params);
        String knowledge = """
                mc_knowledge k JOIN mc_material o ON o.id = k.material_id
                JOIN mc_material m ON m.id=COALESCE(o.merged_into_id,o.id) WHERE m.archived_at IS NULL
                """ + Classifications.subjectScope("m.id", subjectId, params);
        String tasks = "mc_task t WHERE 1=1" + Classifications.taskScope(subjectId, params);
        return db.sql("""
                SELECT task_counts.tasks, material_counts.materials, material_counts.pending_materials,
                       knowledge_counts.pending_knowledge, knowledge_counts.synced, material_counts.metadata,
                       material_counts.unparsed, knowledge_counts.ready_to_sync, knowledge_counts.sync_failed,
                       knowledge_counts.written, knowledge_counts.skipped, knowledge_counts.business_records
                FROM (SELECT COUNT(*) tasks FROM %s) task_counts
                CROSS JOIN (SELECT COUNT(CASE WHEN m.format_code <> 'METADATA' THEN 1 END) materials,
                       COUNT(CASE WHEN m.status = 'PENDING' THEN 1 END) pending_materials,
                       COUNT(CASE WHEN m.format_code = 'METADATA' THEN 1 END) metadata,
                       COUNT(CASE WHEN m.format_code <> 'METADATA' AND NOT EXISTS
                           (SELECT 1 FROM mc_knowledge draft JOIN mc_material o ON o.id=draft.material_id
                             WHERE o.id=m.id OR o.merged_into_id=m.id) THEN 1 END) unparsed
                    FROM %s) material_counts
                CROSS JOIN (SELECT COUNT(CASE WHEN k.status = 'PENDING' THEN 1 END) pending_knowledge,
                       COUNT(CASE WHEN k.status = 'SYNCED' THEN 1 END) synced,
                       COUNT(CASE WHEN k.status = 'APPROVED' THEN 1 END) ready_to_sync,
                       COUNT(CASE WHEN k.status = 'SYNC_FAILED' THEN 1 END) sync_failed,
                       COUNT(CASE WHEN k.status = 'SYNCED' AND COALESCE(k.sync_phase, '-') <> 'SKIPPED' THEN 1 END) written,
                       COUNT(DISTINCT CASE WHEN k.status = 'SYNCED' AND COALESCE(k.sync_phase, '-') <> 'SKIPPED' THEN k.remote_id END) business_records,
                       COUNT(CASE WHEN k.status = 'SYNCED' AND k.sync_phase = 'SKIPPED' THEN 1 END) skipped
                    FROM %s) knowledge_counts
                """.formatted(tasks, materials, knowledge)).params(params).query(Dashboard.class).single();
    }
}
