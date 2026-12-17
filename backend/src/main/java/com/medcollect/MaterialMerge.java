package com.medcollect;

import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class MaterialMerge {
    private final Store store;
    private final Classifications classifications;

    MaterialMerge(Store store, Classifications classifications) {
        this.store = store;
        this.classifications = classifications;
    }

    record Request(@NotBlank @Size(max=36) String sourceId, @Positive int sourceRevision, @Positive int revision,
                   @NotBlank @Size(max=280) String reason) {}

    @Transactional
    void merge(String id, Request input, String actor) {
        if (id.equals(input.sourceId())) throw bad("请选择两份不同的原文记录");
        String note = requireText(input.reason(), "请填写合并原因");
        classifications.lock();
        var ids = List.of(id, input.sourceId());
        var locked = store.db().sql("SELECT id FROM mc_material WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids", ids).query(String.class).list();
        if (locked.size() != 2) throw missing("待合并的原文不存在");
        var target = store.requireUnmerged(store.material(id));
        var source = store.material(input.sourceId());
        if (id.equals(source.mergedIntoId())) return;
        store.requireUnmerged(source);
        if (target.revision() != input.revision() || source.revision() != input.sourceRevision())
            throw conflict("原文已变更，请刷新后核对");
        if (store.db().sql("SELECT COUNT(*) FROM mc_material WHERE merged_into_id=:id").param("id",source.id())
                .query(Integer.class).single() != 0) throw conflict("请将这份原文选作保留原文，它已有并入记录");
        if (!source.pdf() || !target.pdf() || !source.sha256().equals(target.sha256())) {
            throw conflict("仅可合并文件内容完全一致的 PDF");
        }
        try {
            if (Files.mismatch(store.verifiedOriginal(source), store.verifiedOriginal(target)) != -1) {
                throw conflict("仅可合并文件内容完全一致的 PDF");
            }
        } catch (IOException e) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "原件暂不可核对", e);
        }
        if (source.status() == MaterialStatus.APPROVED && target.status() != MaterialStatus.APPROVED)
            throw conflict("请选择已通过原文审核的资料作为保留原文");
        if (store.parseInProgress(source.id()) || store.parseInProgress(target.id()))
            throw conflict("原文正在解析，完成后可合并");
        if (store.db().sql("SELECT COUNT(*) FROM mc_knowledge WHERE material_id IN (:ids) AND status='SYNCING'")
                .param("ids",ids).query(Integer.class).single() != 0) throw conflict("关联稿件正在同步，完成后可合并");

        store.db().sql("""
                INSERT INTO mc_material_class (material_id,class_id)
                SELECT :target,a.class_id FROM mc_material_class a JOIN mc_classification c ON c.id=a.class_id
                WHERE a.material_id=:source AND NOT EXISTS (SELECT 1 FROM mc_material_class t
                    JOIN mc_classification kind ON kind.id=t.class_id WHERE t.material_id=:target
                    AND (t.class_id=a.class_id OR (c.group_code='MATERIAL' AND kind.group_code='MATERIAL')))
                """).param("target",id).param("source",source.id()).update();
        changed(store.db().sql("UPDATE mc_material SET merged_into_id=:target,revision=revision+1 WHERE id=:source AND revision=:revision")
                .param("target",id).param("source",source.id()).param("revision",input.sourceRevision()).update());
        changed(store.db().sql("UPDATE mc_material SET revision=revision+1 WHERE id=:id AND revision=:revision")
                .param("id",id).param("revision",input.revision()).update());
        store.event("MATERIAL",id,"ORIGINAL_MERGED",actor,note+" · 并入原文 "+source.id());
        store.event("MATERIAL",source.id(),"ORIGINAL_MERGED_INTO",actor,note+" · 保留原文 "+id);
    }
}
