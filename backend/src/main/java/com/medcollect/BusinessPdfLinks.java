package com.medcollect;

import static com.medcollect.Support.*;

import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Repairs the generated PDF link of a collector-owned record through the attachment API. */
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
        if (!cdss.writeEnabled()) throw conflict("服务端尚未启用 4.23 同步");
        var lease = id();
        if (!reviews.claimWriter(lease,Duration.ofMinutes(4).toMillis()))
            throw conflict("4.23 正在办理另一条知识，请稍后重试");
        try {
            return repairWithLease(id,revision,actor);
        } finally {
            reviews.releaseWriter(lease);
        }
    }

    private Result repairWithLease(String id, int revision, String actor) {
        var draft = store.knowledge(id);
        if (draft.status()!=Records.KnowledgeStatus.SYNCED || draft.revision()!=revision || "SKIPPED".equals(draft.syncPhase()))
            throw conflict("请选择当前已写入的知识版本");
        var remote = draft.remoteId();
        origins.requireOwned(remote);
        if (!reviews.latestSyncedVersion(draft)) throw conflict("请从最新业务版本办理");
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
            byte[] original = store.bytes(material);
            if (!material.sha256().equals(sha(original))) throw conflict("采集端原件指纹发生变化");
            if (!path.equals(previousPath) && !material.sha256().equals(cdss.pdfChecksum(path))) {
                cdss.uploadPdf(id,store.displayFileName(material),original);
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
        ObjectNode verified = actual;
        transactions.executeWithoutResult(status -> {
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET attachment_url=:path, revision=revision+1
                    WHERE id=:id AND remote_id=:remote AND revision=:revision AND status='SYNCED'
                    """).param("path",path).param("id",id).param("remote",remote).param("revision",revision).update());
            reviews.recordPdfLinkVersion(draft,versionBefore,verified,oldPath,path,actor);
            store.event("KNOWLEDGE",id,"BUSINESS_PDF_PREVIEW_REPAIRED",actor,remote);
        });
        return result(actual,remote,name,path,saved.versionNo()+1);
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
