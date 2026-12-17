package com.medcollect;

import static com.medcollect.Support.*;

import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Repairs the original attachment of a collector-owned record through the attachment API. */
@Service
class BusinessPdfLinks {
    private final Store store;
    private final SyncOrigins origins;
    private final SyncReviews reviews;
    private final KnowledgeWorkflow workflow;
    private final BusinessKnowledge business;
    private final CdssClient cdss;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    BusinessPdfLinks(Store store, SyncOrigins origins, SyncReviews reviews, KnowledgeWorkflow workflow,
                     BusinessKnowledge business, CdssClient cdss, ObjectMapper json, TransactionTemplate transactions) {
        this.store = store;
        this.origins = origins;
        this.reviews = reviews;
        this.workflow = workflow;
        this.business = business;
        this.cdss = cdss;
        this.json = json;
        this.transactions = transactions;
    }

    record Result(String businessId, String fileName, String href, String enabled, String publication, int versionNo) {}

    Result repair(String id, int revision, String actor) {
        return withWriter(() -> repairWithLease(id, revision, actor));
    }

    Result addMissingWord(String id, int revision, String actor) {
        return withWriter(() -> repairAttachmentWithLease(id, revision, actor, true));
    }

    Result repairAttachment(String id, int revision, String actor) {
        return withWriter(() -> repairAttachmentWithLease(id, revision, actor, false));
    }

    private Result withWriter(java.util.function.Supplier<Result> action) {
        if (!cdss.writeEnabled()) throw conflict("服务端尚未启用 4.23 同步");
        var lease = id();
        if (!reviews.claimWriter(lease,Duration.ofMinutes(15).toMillis()))
            throw conflict("4.23 正在办理另一条知识，请稍后重试");
        try {
            return action.get();
        } finally {
            reviews.releaseWriter(lease);
        }
    }

    private Result repairWithLease(String id, int revision, String actor) {
        var draft = currentSynced(id, revision);
        var remote = draft.remoteId();
        var material = store.requireActive(store.material(draft.materialId()));
        if (!material.pdf()) throw conflict("该知识没有可核验的采集 PDF");
        var category = workflow.schema(draft).category();
        var before = business.snapshot(remote,category);
        if (!business.targetCategory(before,draft,category) || before.path("validFlag").asInt()!=1
                || before.path("lockStatus").asInt(-1)!=0 || before.path("attachments").size()!=1
                || !business.attachmentReferencesOnly(before,false))
            throw conflict("仅可刷新具有一个独立 PDF 附件链接、类别有效且未锁定的知识");
        var file = before.path("attachments").path(0);
        String attachmentId = file.path("id").asText("");
        String previousPath = file.path("path").asText("");
        if (!previousPath.startsWith("knowledgeAffix/MedCollect/") || attachmentId.isBlank()
                || !previousPath.equals(business.matchingOriginalPath(before,material)))
            throw conflict("4.23 附件与采集原件指纹不符");

        var saved = reviews.savedVersion(draft).orElseThrow(() -> conflict("缺少已同步版本"));
        ObjectNode baseline = versionSnapshot(saved.afterJson());
        String path = CdssClient.namedPdfPath(id,store.displayFileName(material),material.sha256());
        String name = CdssClient.pdfFileName(path);
        ObjectNode actual = before;
        if (!path.equals(previousPath) || !business.nativePdfPreview(before,path,name)) {
            if (!path.equals(previousPath) && !material.sha256().equals(cdss.pdfChecksum(path))) {
                cdss.uploadOriginal(id, store.displayFileName(material), material, store.verifiedOriginal(material));
            }
            if (!material.sha256().equals(cdss.pdfChecksum(path)))
                throw new CdssClient.RemoteFailure("4.23 新预览地址的 PDF 指纹与原件不符");
            if (!before.equals(business.snapshot(remote,category))) throw conflict("4.23 状态已变化，请重新核对");
            cdss.bindAttachment(remote,path,name,attachmentId);
            actual = business.snapshot(remote,category);
            var bound = actual.path("attachments").path(0);
            if (!business.sameOutsidePdfLinks(before,actual) || actual.path("attachments").size()!=1
                    || !attachmentId.equals(bound.path("id").asText()) || !path.equals(bound.path("path").asText())
                    || !name.equals(bound.path("name").asText()) || !business.nativePdfPreview(actual,path,name))
                throw new CdssClient.RemoteFailure("4.23 业务内容、状态或新标签页链接回读不符");
        }

        if (business.nativePdfPreview(baseline,path,name) && path.equals(baseline.path("attachments").path(0).path("path").asText()))
            return result(actual,remote,name,path,saved.versionNo());
        // A retry can arrive after the attachment was confirmed but before its version was recorded.
        ObjectNode versionBefore = before == actual ? baseline : before;
        String oldPath = versionBefore.path("attachments").path(0).path("path").asText();
        if (before==actual && (!attachmentId.equals(versionBefore.path("attachments").path(0).path("id").asText())
                || oldPath.isBlank() || !oldPath.equals(business.matchingOriginalPath(versionBefore,material))))
            throw conflict("请先核对历史附件和当前预览原件的对应关系");
        store.verifiedOriginal(material);
        recordRepair(draft, versionBefore, actual, oldPath, path, "PDF 原件链接", "BUSINESS_PDF_PREVIEW_REPAIRED", actor);
        return result(actual,remote,name,path,saved.versionNo()+1);
    }

    private Result repairAttachmentWithLease(String id, int revision, String actor, boolean wordOnly) {
        var draft = currentSynced(id, revision);
        String remote = draft.remoteId();
        var material = store.requireActive(store.material(draft.materialId()));
        if (!material.businessAttachment() || (wordOnly && !material.word())) throw conflict("该知识没有可补绑的业务原件");
        var category = workflow.schema(draft).category();
        var saved = reviews.savedVersion(draft).orElseThrow(() -> conflict("缺少已同步版本"));
        var baseline = versionSnapshot(saved.afterJson());
        var before = business.snapshot(remote, category);
        if (!business.targetCategory(before, draft, category) || !BusinessKnowledge.metadataEditable(before)
                || !business.sameOutsidePdfLinks(baseline, before))
            throw conflict("请核对最新业务内容。仅可补绑类别有效、停用、未发布且未锁定的采集知识");

        String displayName = store.displayFileName(material);
        String path = business.matchingOriginalPath(before, material);
        String attachmentId = id.replace("-", "");
        var original = store.verifiedOriginal(material);
        ObjectNode actual = before;
        if (path == null) {
            cdss.validateOriginalTransfer(material);
            if (!baseline.path("attachments").equals(before.path("attachments"))
                    || before.path("attachments").valueStream().anyMatch(row -> attachmentId.equals(row.path("id").asText()))) {
                throw conflict("已有附件关系发生变化，请从知识修订中核对原件");
            }
            path = CdssClient.namedOriginalPath(id, displayName, material.sha256(), material.formatCode());
            if (!material.sha256().equals(cdss.attachmentChecksum(path, material.pdf()))) {
                path = cdss.uploadOriginal(id, displayName, material, original);
            }
            if (!material.sha256().equals(cdss.attachmentChecksum(path, material.pdf())))
                throw new CdssClient.RemoteFailure("4.23 上传的文件校验值与原件不符");
            if (!before.equals(business.snapshot(remote, category))) throw conflict("4.23 状态已变化，请重新核对");
            cdss.bindAttachment(remote, path, CdssClient.pdfFileName(path), attachmentId);
            actual = business.snapshot(remote, category);
            String preserved = business.restoreReferences(before.path("content").asText(), actual);
            if (preserved != null) {
                cdss.update(remote, business.attachmentReferenceForm(actual, category, preserved));
                actual = business.snapshot(remote, category);
            }
        }
        String name = business.attachmentName(actual, path);
        if (!business.sameOutsidePdfLinks(before, actual)) throw conflict("4.23 正文或状态变化，请核对附件与同步记录");
        String content = business.readableAttachmentContent(actual, path, name);
        if (content != null) {
            var withAttachment = actual;
            cdss.update(remote, business.attachmentReferenceForm(actual, category, content));
            actual = business.snapshot(remote, category);
            if (!actual.path("attachments").equals(withAttachment.path("attachments"))) throw conflict("4.23 附件关系发生变化");
        }
        if (!business.sameOutsidePdfLinks(before, actual) || !business.originalLink(actual, path)
                || !material.sha256().equals(cdss.attachmentChecksum(path, material.pdf()))) {
            throw conflict("4.23 原件、正文或状态与修复要求不符，请核对附件与同步记录");
        }
        if (before == actual && business.originalLink(baseline, path)) return result(actual, remote, name, path, saved.versionNo());
        recordRepair(draft, before == actual ? baseline : before, actual, "", path, "原件链接", "BUSINESS_ORIGINAL_REPAIRED", actor);
        return result(actual, remote, name, path, saved.versionNo() + 1);
    }

    private Records.Knowledge currentSynced(String id, int revision) {
        var draft = store.knowledge(id);
        if (draft.status() != Records.KnowledgeStatus.SYNCED || draft.revision() != revision || "SKIPPED".equals(draft.syncPhase()))
            throw conflict("请选择当前已写入的知识版本");
        origins.requireOwned(draft.remoteId());
        if (!reviews.latestSyncedVersion(draft)) throw conflict("请从最新业务版本办理");
        return draft;
    }

    private void recordRepair(Records.Knowledge draft, ObjectNode before, ObjectNode after, String oldPath, String path,
                              String label, String event, String actor) {
        transactions.executeWithoutResult(status -> {
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET attachment_url=:path, revision=revision+1
                    WHERE id=:id AND remote_id=:remote AND revision=:revision AND status='SYNCED'
                    """).param("path",path).param("id",draft.id()).param("remote",draft.remoteId()).param("revision",draft.revision()).update());
            reviews.recordOriginalLinkVersion(draft,before,after,label,oldPath,path,actor);
            store.event("KNOWLEDGE",draft.id(),event,actor,draft.remoteId());
        });
    }

    private ObjectNode versionSnapshot(String source) {
        try {
            JsonNode value = json.readTree(source);
            if (value instanceof ObjectNode object) return object;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // Fail before using a malformed history entry as the repair baseline.
        }
        throw conflict("已同步版本的业务快照不可识别");
    }

    private Result result(ObjectNode current, String remote, String name, String path, int version) {
        return new Result(remote,name,cdss.attachmentUrl(path),current.path("isStart").asText(),
                current.path("releaseStatus").asText(),version);
    }
}
