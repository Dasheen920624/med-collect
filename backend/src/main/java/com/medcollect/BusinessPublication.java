package com.medcollect;

import static com.medcollect.Support.*;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** Changes publication status only for verified versions created by this collector. */
@Service
class BusinessPublication {
    private final Store store;
    private final SyncOrigins origins;
    private final SyncReviews reviews;
    private final BusinessKnowledge business;
    private final KnowledgeWorkflow workflow;
    private final CdssClient cdss;

    BusinessPublication(Store store, SyncOrigins origins, SyncReviews reviews, BusinessKnowledge business,
                        KnowledgeWorkflow workflow, CdssClient cdss) {
        this.store = store;
        this.origins = origins;
        this.reviews = reviews;
        this.business = business;
        this.workflow = workflow;
        this.cdss = cdss;
    }

    enum Action { STOP, PUBLISH, REMOVE_DUPLICATE }
    record State(String businessId, int enabled, int publication, int validFlag) {}

    State change(String id, int revision, Action action, String referenceId, String note, String actor) {
        if (!cdss.writeEnabled()) throw conflict("服务端尚未启用 4.23 同步");
        String lease = id();
        if (!reviews.claimWriter(lease, java.time.Duration.ofMinutes(4).toMillis()))
            throw conflict("4.23 正在办理另一条知识，请稍后重试");
        try {
            return changeWithLease(id, revision, action, referenceId, requireText(note,"请填写业务状态变更依据"), actor);
        } catch (CdssClient.RemoteFailure failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, failure.getMessage(), failure);
        } finally {
            reviews.releaseWriter(lease);
        }
    }

    private State changeWithLease(String id, int revision, Action action, String referenceId, String note, String actor) {
        var draft = store.knowledge(id);
        var original = store.material(draft.materialId());
        if (draft.status() != Records.KnowledgeStatus.SYNCED || draft.revision() != revision
                || !"17".equals(draft.typeCode()) || !original.pdf() || "SKIPPED".equals(draft.syncPhase()))
            throw conflict("请选择当前已同步的 PDF 临床指南");
        String target = draft.remoteId();
        origins.requireOwned(target);
        if (!reviews.latestSyncedVersion(draft)) throw conflict("请从最新业务版本办理");
        var category = workflow.schema(draft).category();
        if (action == Action.REMOVE_DUPLICATE && cdss.knowledgeDeleted(target,category.type())) {
            record(id, target, "BUSINESS_DUPLICATE_REMOVED", "2", note, actor);
            return new State(target,0,2,-1);
        }
        store.requireActive(original);
        var before = business.snapshot(target, category);
        if (!business.targetCategory(before, draft, category) || before.path("lockStatus").asInt(-1) != 0
                || before.path("validFlag").asInt() != 1)
            throw conflict("4.23 的知识分类或锁定状态已变化，请重新核对");
        int enabled = before.path("isStart").asInt(-1), release = before.path("releaseStatus").asInt(-1);
        if (action == Action.STOP) {
            if (enabled != 0 || release == 1) cdss.suspendKnowledge(target, release == 1, note);
        } else if (action == Action.PUBLISH) {
            requirePublishable(draft, original, before);
            if (enabled != 1 || release != 1) cdss.publishKnowledge(target);
        } else {
            if (enabled != 0 || release == 1) throw conflict("请先停用待移除的重复知识");
            String reference = BusinessLiterature.key(referenceId);
            if (target.equals(reference)) throw bad("请选择原有知识作为对照");
            var duplicate = business.snapshot(reference, category);
            if (duplicate.path("validFlag").asInt() != 1 || !"17".equals(duplicate.path("type").asText())
                    || before.path("attachments").size() != 1 || duplicate.path("attachments").size() != 1
                    || business.matchingOriginalPath(before, original) == null
                    || business.matchingOriginalPath(duplicate, original) == null)
                throw conflict("两条指南的 PDF 原件未核对为同一文件");
            cdss.removeDuplicateKnowledge(target);
            if (!cdss.knowledgeDeleted(target,category.type())) throw new CdssClient.RemoteFailure("4.23 未回读到已删除状态");
            record(id, target, "BUSINESS_DUPLICATE_REMOVED", "2", note, actor);
            return new State(target,0,2,-1);
        }
        var after = business.snapshot(target, category);
        enabled = after.path("isStart").asInt(-1);
        release = after.path("releaseStatus").asInt(-1);
        int valid = after.path("validFlag").asInt(-1);
        if (valid != 1 || (action == Action.PUBLISH ? enabled != 1 || release != 1 : enabled != 0 || release == 1)
                || !stableContent(before).equals(stableContent(after)))
            throw new CdssClient.RemoteFailure("4.23 回读的业务状态或内容不符，请核对");
        record(id, target, action == Action.PUBLISH ? "BUSINESS_PUBLISHED" : "BUSINESS_SUSPENDED",
                String.valueOf(release), note, actor);
        return new State(target,enabled,release,valid);
    }

    private void requirePublishable(Records.Knowledge draft, Records.Material original, ObjectNode snapshot) {
        if (!reviews.isGuideQualityRevision(draft) || trim(original.sourceUrl()).isEmpty())
            throw conflict("请先核对原始来源并同步已审核的指南修订稿");
        var saved = reviews.savedVersion(draft).orElseThrow(() -> conflict("缺少已审核同步版本"));
        var checked = business.readback(draft, original, snapshot, null, saved,
                original.sha256().equals(sha(store.bytes(original))));
        workflow.validateBusinessValues(draft,true);
        if (!checked.receipt().verified() || !Boolean.TRUE.equals(checked.receipt().pdfMatches())
                || !Boolean.TRUE.equals(checked.originalMatches()) || !checked.sourceMatches()
                || !checked.relationsMatch() || !checked.fieldsMatch() || !checked.qualityIssues().isEmpty()
                || snapshot.path("attachments").size() != 1)
            throw conflict("4.23 内容、字典或原件尚未通过发布前核验");
    }

    private ObjectNode stableContent(ObjectNode snapshot) {
        var content = snapshot.deepCopy();
        content.remove(java.util.List.of("isStart","releaseStatus","submitStatus","auditStatus","modifyTime"));
        return content;
    }

    private void record(String id, String target, String event, String release, String note, String actor) {
        store.db().sql("UPDATE mc_knowledge SET business_release=:release WHERE remote_id=:target AND status='SYNCED'")
                .param("release",release).param("target",target).update();
        long exists = store.db().sql("SELECT COUNT(*) FROM mc_event WHERE entity_type='KNOWLEDGE' AND entity_id=:id AND action=:action")
                .param("id",id).param("action",event).query(Long.class).single();
        if (exists == 0) store.event("KNOWLEDGE",id,event,actor,note);
    }
}
