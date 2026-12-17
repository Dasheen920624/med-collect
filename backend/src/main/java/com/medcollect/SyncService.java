package com.medcollect;

import static com.medcollect.BusinessKnowledge.marker;
import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import java.sql.Types;
import java.time.Duration;
import java.util.concurrent.Executor;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class SyncService {
    private static final Logger log = LoggerFactory.getLogger(SyncService.class);
    private static final long LEASE_MILLIS = Duration.ofMinutes(30).toMillis();
    private static final String CREATE_REQUESTED = "SYNC_CREATE_REQUESTED";
    private static final String CREATE_RECEIVED = "CREATE_RECEIVED";
    private final Store store;
    private final KnowledgeWorkflow workflow;
    private final KnowledgeTemplates templates;
    private final CdssClient cdss;
    private final BusinessKnowledge business;
    private final SyncReviews reviews;
    private final SyncOrigins origins;
    private final Executor workers;
    private final TransactionTemplate transactions;

    SyncService(Store store, KnowledgeWorkflow workflow, KnowledgeTemplates templates, CdssClient cdss,
                BusinessKnowledge business, SyncReviews reviews,
                @Qualifier("workExecutor") Executor workers, TransactionTemplate transactions, SyncOrigins origins) {
        this.store = store;
        this.workflow = workflow;
        this.templates = templates;
        this.cdss = cdss;
        this.business = business;
        this.reviews = reviews;
        this.origins = origins;
        this.workers = workers;
        this.transactions = transactions;
    }

    KnowledgeWorkflow.Detail start(String id, int revision, String actor) {
        if (!cdss.writeEnabled()) throw conflict("服务端尚未启用 4.23 同步");
        Knowledge current = store.knowledge(id);
        Material material = store.material(current.materialId());
        var approval = reviews.approved(id).orElse(null);
        requireWriteAuthority(current, approval);
        boolean metadata = approval != null && approval.plan().metadataCorrection();
        if (material.businessAttachment() && (approval == null || approval.plan().uploadOriginal())) {
            cdss.validateOriginalTransfer(material);
        }
        if (!metadata) workflow.requireSource(material, current.typeCode());
        if (!metadata && current.syncPhase() == null && approval != null && approval.plan().operation() != BusinessKnowledge.Operation.SKIP) {
            workflow.requireManualQuality(current, material);
        }
        String token = id();
        transactions.executeWithoutResult(tx -> {
            store.lockActiveMaterial(store.knowledge(id).materialId());
            if (!reviews.claimWriter(token, LEASE_MILLIS)) throw conflict("其他知识正在同步，请稍后重试");
            long now = store.now();
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET status = 'SYNCING', sync_lease = :lease, sync_token = :token,
                      sync_error = NULL, revision = revision + 1, updated_at = :now
                    WHERE id = :id AND revision = :revision AND (
                      status IN ('APPROVED', 'SYNC_FAILED') OR (status = 'SYNCING' AND sync_lease < :now)
                    )
                    """).param("id", id).param("revision", revision).param("lease", now + LEASE_MILLIS)
                    .param("now", now).param("token", token).update());
            store.event("KNOWLEDGE", id, "SYNC_STARTED", actor, marker(id));
        });
        try {
            workers.execute(() -> synchronize(id, token, actor));
        } catch (org.springframework.core.task.TaskRejectedException e) {
            finish(id, token, actor, KnowledgeStatus.SYNC_FAILED, "同步执行队列已满");
        }
        return workflow.detail(id);
    }

    private void synchronize(String id, String token, String actor) {
        try {
            Knowledge knowledge = owned(id, token);
            Material material = store.requireActive(store.material(knowledge.materialId()));
            var schema = workflow.schema(knowledge);
            var approval = reviews.approved(id).orElse(null);
            requireWriteAuthority(knowledge, approval);
            if (!templates.liveDestination(schema.category(), knowledge.knowledgeClass())) {
                categoryChanged(knowledge);
            }
            if (approval != null && approval.plan().target() != null) {
                syncMatched(knowledge, material, schema, approval, token, actor);
                return;
            }
            String remoteId = knowledge.remoteId();
            if (remoteId == null || CREATE_RECEIVED.equals(knowledge.syncPhase())) remoteId = saveRecord(knowledge, material, schema, approval, token, actor);
            else if (!business.targetCategory(business.snapshot(remoteId,schema.category()), knowledge, schema.category())) categoryChanged(knowledge);
            if (material.businessAttachment()) {
                syncOriginal(owned(id, token), material, remoteId, token, actor, null);
                restoreNewOriginalReferences(knowledge, material, schema, remoteId);
                ensureReadableOriginalReferences(id, material, remoteId, schema.category(), token);
            }
            ObjectNode actual = business.snapshot(remoteId, schema.category());
            business.verifyCreated(knowledge, material, actual, true, legacyCreation(id));
            complete(id, token, actor, remoteId, approval, actual, false);
        } catch (BusinessKnowledge.ReviewChanged e) {
            redoReview(id, token, actor, e.getMessage());
        } catch (CdssClient.RemoteFailure e) {
            finish(id, token, actor, KnowledgeStatus.SYNC_FAILED, e.getMessage());
        } catch (ResponseStatusException e) {
            finish(id, token, actor, KnowledgeStatus.SYNC_FAILED, e.getReason());
        } catch (RuntimeException e) {
            log.warn("Sync failed for knowledge {}", id, e);
            finish(id, token, actor, KnowledgeStatus.SYNC_FAILED, "同步中断，请核对同步明细后重试");
        } finally {
            try { reviews.releaseWriter(token); }
            catch (RuntimeException e) { log.warn("Could not release the knowledge sync lease", e); }
        }
    }

    private void categoryChanged(Knowledge knowledge) {
        String message = "4.23 业务入口或知识类别已失效，请核对业务分类";
        if (knowledge.syncPhase() != null) throw new CdssClient.RemoteFailure(message + "及已有写入回执");
        throw new BusinessKnowledge.ReviewChanged(message + "并重新审核");
    }

    private void requireWriteAuthority(Knowledge draft, SyncReviews.Approved approval) {
        if (draft.status() == KnowledgeStatus.REFERENCE_ONLY) throw conflict(SyncOrigins.PROTECTED);
        var plan = approval == null ? null : approval.plan();
        if (plan != null && plan.target() != null) {
            if (plan.operation() == BusinessKnowledge.Operation.SKIP && draft.syncPhase() == null && draft.remoteId() == null) return;
            if (plan.operation() != BusinessKnowledge.Operation.UPDATE) throw conflict(SyncOrigins.PROTECTED);
            origins.requireOwned(plan.target().id());
            if (draft.remoteId() != null && !plan.target().id().equals(draft.remoteId())) throw conflict("同步目标与审核目标不符");
            return;
        }
        if (plan != null && plan.operation() != BusinessKnowledge.Operation.CREATE) throw conflict("请重新核对同步目标");
        if (CREATE_RECEIVED.equals(draft.syncPhase()) && draft.remoteId() != null && plan != null) return;
        if (draft.remoteId() != null) {
            if (!origins.createdBy(draft.remoteId(), draft.id())) throw conflict(SyncOrigins.PROTECTED);
            return;
        }
        // Pre-versioned installations also persisted POSTING before issuing their approved CREATE request.
        if ("POSTING".equals(draft.syncPhase()) && (plan != null || legacyCreation(draft.id()))) return;
        if (plan == null || draft.syncPhase() != null) throw conflict("同步前须检查 4.23 重复与差异，并完成当前稿件的人工审核");
    }

    private String saveRecord(Knowledge knowledge, Material material, KnowledgeTemplates.Schema schema,
                              SyncReviews.Approved approval, String token, String actor) {
        var category = schema.category();
        String remoteId;
        String attachment = knowledge.attachmentUrl();
        boolean legacy = legacyCreation(knowledge.id());
        if (CREATE_RECEIVED.equals(knowledge.syncPhase())) {
            remoteId = knowledge.remoteId();
        } else if ("POSTING".equals(knowledge.syncPhase())) {
            if (!legacy) throw new CdssClient.RemoteFailure("上次新增未取得业务主键。请在 4.23 核查同类同名或同 DOI 的记录及保存日志");
            remoteId = cdss.findCreated(category.type(), category.childType(), knowledge.title(), marker(knowledge.id()));
            if (remoteId == null) {
                throw new CdssClient.RemoteFailure("上次新增结果待核实。请在 4.23 按标题及备注 "
                        + marker(knowledge.id()) + " 核对后重试");
            }
        } else {
            templates.validateClass(category, knowledge.knowledgeClass(), true);
            workflow.validateBusinessValues(knowledge,true);
            business.verifyCreate(knowledge, material, approval.plan());
            var form = business.createForm(knowledge, material, schema);
            business.requirePublishableForm(form, material);
            cdss.prepareWrite();
            if (material.businessAttachment()) attachment = prepareOriginal(knowledge, material);
            checkpoint(knowledge.id(), token, actor, "POSTING", null, attachment);
            try {
                remoteId = cdss.create(form);
            } catch (CdssClient.Rejected e) {
                checkpoint(knowledge.id(), token, actor, null, null, null);
                throw e;
            }
            checkpoint(knowledge.id(), token, actor, CREATE_RECEIVED, remoteId, attachment);
            legacy = false;
        }
        business.verifyCreated(knowledge, material, business.snapshot(remoteId, category), false, legacy);
        checkpoint(knowledge.id(), token, actor, "CREATED", remoteId, attachment);
        return remoteId;
    }

    private void syncMatched(Knowledge knowledge, Material material, KnowledgeTemplates.Schema schema,
                             SyncReviews.Approved approval, String token, String actor) {
        var plan = approval.plan();
        String id = knowledge.id();
        String remoteId = plan.target().id();
        if (reviews.incompleteWrite(id, remoteId)) {
            throw new CdssClient.RemoteFailure("该业务记录有未完成的同步，请先核对并恢复该操作");
        }
        ObjectNode current = business.snapshot(remoteId, schema.category());
        boolean reclassifying = plan.guideReclassification();
        if (reviews.isGuideQualityRevision(knowledge) && !BusinessKnowledge.stoppedAndUnlocked(current)) {
            throw new BusinessKnowledge.ReviewChanged("指南的停用状态已变化，请重新核对");
        }
        boolean targetCategory = business.targetCategory(current, knowledge, schema.category());
        if (!targetCategory && !(reclassifying && business.eligibleGuideOrigin(current))) categoryChanged(knowledge);
        if (knowledge.syncPhase() == null && !plan.baseline().equals(BusinessKnowledge.fingerprint(current))) {
            throw new BusinessKnowledge.ReviewChanged("4.23 原业务记录在审核后发生变化，请重新对比并审核");
        }
        if (plan.operation() == BusinessKnowledge.Operation.SKIP) {
            if (!business.receipt(knowledge,material,current,plan).verified()) {
                throw new BusinessKnowledge.ReviewChanged("4.23 正文或原件与审核时不同，请重新查重并审核");
            }
            complete(id, token, actor, remoteId, approval, current, true);
            return;
        }
        origins.requireOwned(remoteId);
        if (material.businessAttachment() && !plan.metadataCorrection() && !plan.uploadOriginal()
                && business.matchingOriginalPath(current, material) == null) {
            throw new BusinessKnowledge.ReviewChanged("业务知识缺少原件，请重新核对同步差异并审核");
        }
        if (knowledge.syncPhase() == null || "UPDATE_POSTING".equals(knowledge.syncPhase())) {
            String attachment = knowledge.attachmentUrl();
            if (!business.matchesUpdate(plan, current, false)) {
                if (!plan.baseline().equals(BusinessKnowledge.fingerprint(current))) {
                    if (knowledge.syncPhase() == null) throw new BusinessKnowledge.ReviewChanged("4.23 原业务记录已变化，请重新对比并审核");
                    throw new CdssClient.RemoteFailure("4.23 当前内容与审核稿不一致，请核对上次保存结果");
                }
                if (current.path("lockStatus").asInt() != 0) throw new CdssClient.RemoteFailure("4.23 业务知识处于锁定状态");
                if (reclassifying) {
                    if (!business.eligibleGuideOrigin(current)) categoryChanged(knowledge);
                    business.verifyGuideReclassification(knowledge, material, plan);
                } else if (plan.similarityChecked()) {
                    business.verifyContentRevision(knowledge, material, plan);
                }
                if (plan.metadataCorrection()) {
                    if (!BusinessKnowledge.metadataEditable(current)) throw conflict("业务知识已启用、发布或锁定，请核对状态");
                } else {
                    templates.validateClass(schema.category(), knowledge.knowledgeClass(), true);
                    workflow.validateBusinessValues(knowledge,true);
                    business.requirePublishableForm(plan.form(), material);
                }
                cdss.prepareWrite();
                if (plan.uploadOriginal()) attachment = prepareOriginal(knowledge, material);
                checkpoint(id, token, actor, "UPDATE_POSTING", remoteId, attachment);
                cdss.update(remoteId, business.updateForm(plan,schema.category(),plan.form().get("content")));
            }
            checkpoint(id, token, actor, "UPDATED", remoteId, attachment);
        }
        current = business.snapshot(remoteId, schema.category());
        if (plan.metadataCorrection() && plan.before().path("attachments").valueStream().anyMatch(file -> {
            String path = file.path("path").asText();
            return business.nativePdfPreview(plan.before(),path,CdssClient.pdfFileName(path));
        })) current = refreshNativePdfPreviews(remoteId,schema.category(),current);
        if (!business.matchesUpdate(plan, current, plan.uploadOriginal())) {
            throw new CdssClient.RemoteFailure("4.23 当前内容与已审核版本不一致，请核对业务详情");
        }
        if (plan.metadataCorrection()) {
            complete(id, token, actor, remoteId, approval, current, false);
            return;
        }
        if (plan.uploadOriginal()) {
            syncOriginal(owned(id, token), material, remoteId, token, actor, plan.replacementAttachmentId());
            current = business.snapshot(remoteId, schema.category());
            if (!business.matchesUpdate(plan, current, true)) {
                throw new CdssClient.RemoteFailure("4.23 附件写入期间业务正文发生变化，请核对业务详情");
            }
            String references = plan.replacementAttachmentId() == null ? business.restoreReferences(plan, current) : null;
            if (references != null) {
                cdss.update(remoteId, business.updateForm(plan,schema.category(),references));
                current = business.snapshot(remoteId, schema.category());
                if (business.restoreReferences(plan, current) != null || !business.matchesUpdate(plan, current, true)) {
                    throw new CdssClient.RemoteFailure("4.23 更新回读时未保留已审核正文或参考文献");
                }
            }
        }
        if (material.businessAttachment()) current = ensureReadableOriginalReferences(id, material, remoteId, schema.category(), token);
        if (!business.receipt(knowledge,material,current,plan).verified()) {
            throw new CdssClient.RemoteFailure("4.23 回读的标题、类别、摘要或原件与已审核更新不一致");
        }
        complete(id, token, actor, remoteId, approval, current, false);
    }

    private void syncOriginal(Knowledge knowledge, Material material, String remoteId, String token, String actor, String replacementId) {
        origins.requireOwned(remoteId);
        if ("ATTACHED".equals(knowledge.syncPhase())) return;
        String displayName = store.displayFileName(material);
        String namedPath = CdssClient.namedOriginalPath(knowledge.id(), displayName, material.sha256(), material.formatCode());
        String attachment = knowledge.attachmentUrl();
        if (attachment == null) {
            attachment = prepareOriginal(knowledge, material);
        }
        if (!material.sha256().equals(cdss.attachmentChecksum(attachment, material.pdf()))) {
            throw new CdssClient.RemoteFailure("4.23 上传的文件校验值与原件不符，未确认附件绑定");
        }
        if (!"UPLOADED".equals(knowledge.syncPhase())) checkpoint(knowledge.id(), token, actor, "UPLOADED", remoteId, attachment);
        if (!cdss.hasAttachment(remoteId, attachment)) {
            String attachmentId = knowledge.id().replace("-", "");
            if (replacementId != null) {
                var attached = cdss.attachments(remoteId).valueStream().filter(node -> node.path("validFlag").asInt(1)==1).toList();
                if (attached.size() != 1 || !replacementId.equals(attached.getFirst().path("id").asText()))
                    throw new CdssClient.RemoteFailure("4.23 已审核的待更换附件发生变化");
                attachmentId = replacementId;
            }
            cdss.bindAttachment(remoteId, attachment,
                    namedPath.equals(attachment) ? CdssClient.pdfFileName(attachment) : displayName, attachmentId);
        }
        if (!cdss.hasAttachment(remoteId, attachment)) {
            throw new CdssClient.RemoteFailure("4.23 已响应附件绑定，复查时尚未找到附件");
        }
        checkpoint(knowledge.id(), token, actor, "ATTACHED", remoteId, attachment);
    }

    private String prepareOriginal(Knowledge draft, Material material) {
        var local = store.verifiedOriginal(material);
        String name = store.displayFileName(material);
        String target = CdssClient.namedOriginalPath(draft.id(), name, material.sha256(), material.formatCode());
        if (material.sha256().equals(cdss.attachmentChecksum(target, material.pdf()))) return target;
        String path = cdss.uploadOriginal(draft.id(), name, material, local);
        if (!material.sha256().equals(cdss.attachmentChecksum(path, material.pdf()))) {
            throw new CdssClient.RemoteFailure("4.23 暂未返回与原件一致的文件，知识尚未写入");
        }
        return path;
    }

    private void restoreNewOriginalReferences(Knowledge draft, Material material, KnowledgeTemplates.Schema schema, String remoteId) {
        var current = business.snapshot(remoteId, schema.category());
        String approved = business.createForm(draft, material, schema).get("content");
        String restored = business.restoreReferences(approved, current);
        if (restored != null) cdss.update(remoteId, business.attachmentReferenceForm(current, schema.category(), restored));
    }

    private ObjectNode ensureReadableOriginalReferences(String id, Material material, String remoteId,
                                                   KnowledgeTemplates.Category category, String token) {
        Knowledge draft = owned(id, token);
        ObjectNode current = business.snapshot(remoteId, category);
        String originalPath = draft.attachmentUrl();
        if (originalPath == null) originalPath = business.matchingOriginalPath(current, material);
        if (originalPath == null) throw new CdssClient.RemoteFailure("4.23 未回读到知识原件");
        String content = business.readableAttachmentContent(current, originalPath, business.attachmentName(current, originalPath));
        if (content != null) {
            cdss.update(remoteId, business.attachmentReferenceForm(current, category, content));
            ObjectNode after = business.snapshot(remoteId, category);
            if (!business.sameOutsidePdfLinks(current, after) || !current.path("attachments").equals(after.path("attachments"))) {
                throw new CdssClient.RemoteFailure("4.23 保存原件链接后，业务正文、附件关系或状态发生变化");
            }
            current = after;
        }
        if (material.pdf()) current = refreshNativePdfPreviews(remoteId, category, current);
        if (!business.originalLink(current, originalPath)) throw new CdssClient.RemoteFailure("4.23 未回读到可打开的原件链接");
        return current;
    }

    private ObjectNode refreshNativePdfPreviews(String remoteId, KnowledgeTemplates.Category category, ObjectNode current) {
        if (!business.attachmentReferencesOnly(current,true)) return current;
        for (var file : current.path("attachments")) {
            String path = file.path("path").asText();
            String attachmentId = file.path("id").asText();
            if (!path.startsWith("knowledgeAffix/MedCollect/") || attachmentId.isBlank()
                    || !path.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")
                    || business.nativePdfPreview(current,path,CdssClient.pdfFileName(path))) continue;
            // Native attachment binding regenerates the new-tab links after a body save.
            cdss.bindAttachment(remoteId,path,file.path("name").asText(),attachmentId);
            ObjectNode saved = business.snapshot(remoteId,category);
            if (!business.sameOutsidePdfLinks(current,saved) || !current.path("attachments").equals(saved.path("attachments"))
                    || !business.nativePdfPreview(saved,path,CdssClient.pdfFileName(path))) {
                throw new CdssClient.RemoteFailure("4.23 未回读到可在新标签页打开的 PDF 原件");
            }
            return saved;
        }
        return current;
    }

    BusinessKnowledge.Readback receipt(String id) {
        Knowledge draft = store.knowledge(id);
        if (draft.remoteId() == null || draft.status() != KnowledgeStatus.SYNCED) throw conflict("该稿件尚无已完成的业务同步回执");
        Material material = store.material(draft.materialId());
        var current = business.snapshot(draft.remoteId(),workflow.schema(draft).category());
        String release = current.path("releaseStatus").asText(null);
        store.db().sql("""
                UPDATE mc_knowledge SET business_release = :state WHERE remote_id = :remote AND status = 'SYNCED'
                  AND (business_release <> :state OR (business_release IS NULL AND :state IS NOT NULL)
                    OR (business_release IS NOT NULL AND :state IS NULL))
                """).param("state", release, Types.VARCHAR).param("remote", draft.remoteId()).update();
        return business.readback(draft, material, current, reviews.approved(id).map(SyncReviews.Approved::plan).orElse(null),
                reviews.savedVersion(draft).orElse(null), originalMatches(material));
    }

    private Boolean originalMatches(Material material) {
        if ("METADATA".equals(material.formatCode())) return null;
        try {
            store.verifiedOriginal(material);
            return true;
        } catch (ResponseStatusException e) {
            return false;
        }
    }

    KnowledgeWorkflow.Detail resetUncertain(String id, int revision, String note, String actor) {
        String reason = requireText(note, "请记录已在 4.23 核对的结果");
        Knowledge knowledge = store.knowledge(id);
        if (knowledge.status() != KnowledgeStatus.SYNC_FAILED || knowledge.remoteId() != null
                || !"POSTING".equals(knowledge.syncPhase()) || knowledge.revision() != revision) {
            throw conflict("仅待核实且无业务主键的新增可重新排队");
        }
        var category = workflow.schema(knowledge).category();
        if (cdss.findCreated(category.type(), category.childType(), knowledge.title(), marker(id)) != null) {
            throw conflict("已在业务系统找到对应记录，请直接重试同步以读取回执");
        }
        if (!legacyCreation(id) && business.hasCreateMatch(knowledge, store.material(knowledge.materialId()))) {
            throw conflict("4.23 仍有匹配知识，请根据保存日志核查新增结果，避免重复写入");
        }
        transactions.executeWithoutResult(tx -> {
            store.lockActiveMaterial(knowledge.materialId());
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET sync_phase = NULL, sync_error = NULL, revision = revision + 1, updated_at = :now
                    WHERE id = :id AND revision = :revision AND status = 'SYNC_FAILED' AND sync_phase = 'POSTING'
                    AND remote_id IS NULL
                    """).param("id", id).param("revision", revision).param("now", store.now()).update());
            store.event("KNOWLEDGE", id, "SYNC_RESET", actor, reason);
        });
        return workflow.detail(id);
    }

    private Knowledge owned(String id, String token) {
        var knowledge = store.knowledge(id);
        if (!token.equals(knowledge.syncToken())) throw conflict("同步任务状态已变化");
        return knowledge;
    }

    private boolean legacyCreation(String id) {
        var events = store.db().sql("""
                SELECT action FROM mc_event WHERE entity_type = 'KNOWLEDGE' AND entity_id = :id
                  AND action IN ('SYNC_POSTING', :requested)
                """).param("id", id).param("requested", CREATE_REQUESTED).query(String.class).list();
        return events.contains("SYNC_POSTING") && !events.contains(CREATE_REQUESTED);
    }

    private void checkpoint(String id, String token, String actor, String phase, String remote, String attachment) {
        transactions.executeWithoutResult(tx -> {
            reviews.renewWriter(token, LEASE_MILLIS);
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET sync_phase = :phase, remote_id = :remote, attachment_url = :attachment,
                      sync_lease = :lease, updated_at = :now WHERE id = :id AND status = 'SYNCING' AND sync_token = :token
                    """).param("phase", phase, Types.VARCHAR).param("remote", remote, Types.VARCHAR)
                    .param("attachment", attachment, Types.VARCHAR).param("lease", store.now() + LEASE_MILLIS)
                    .param("now", store.now()).param("id", id).param("token", token).update());
            store.event("KNOWLEDGE", id, phase == null ? "SYNC_REJECTED" : "POSTING".equals(phase) ? CREATE_REQUESTED : "SYNC_" + phase,
                    actor, attachment == null ? remote : attachment);
            if ("CREATED".equals(phase)) origins.recordCreation(remote, id);
        });
    }

    private void finish(String id, String token, String actor, KnowledgeStatus status, String message) {
        transactions.executeWithoutResult(tx -> {
            int updated = store.db().sql("""
                    UPDATE mc_knowledge SET status = :status, sync_lease = NULL, sync_token = NULL, sync_error = :error,
                      updated_at = :now, revision = revision + 1
                    WHERE id = :id AND status = 'SYNCING' AND sync_token = :token
                    """).param("status", status.name())
                    .param("error", status == KnowledgeStatus.SYNC_FAILED ? limit(message, 1000) : null, Types.VARCHAR)
                    .param("now", store.now()).param("id", id).param("token", token).update();
            if (updated == 1) store.event("KNOWLEDGE", id, status.name(), actor, message);
            reviews.releaseWriter(token);
        });
    }

    private void complete(String id, String token, String actor, String remoteId, SyncReviews.Approved approval,
                          ObjectNode actual, boolean skipped) {
        transactions.executeWithoutResult(tx -> {
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET status = 'SYNCED', remote_id = :remote, business_release = :release,
                      sync_phase = CASE WHEN :skip = 1 THEN 'SKIPPED' ELSE sync_phase END,
                      sync_lease = NULL, sync_token = NULL, sync_error = NULL, revision = revision + 1, updated_at = :now
                    WHERE id = :id AND status = 'SYNCING' AND sync_token = :token
                    """).param("id", id).param("remote", remoteId).param("release",actual.path("releaseStatus").asText(null), Types.VARCHAR)
                    .param("skip", skipped ? 1 : 0).param("now", store.now())
                    .param("token", token).update());
            if (approval != null && !skipped) reviews.recordVersion(id, remoteId, approval, actual);
            store.event("KNOWLEDGE", id, skipped ? "SYNC_SKIPPED" : "SYNCED", actor, remoteId);
            reviews.releaseWriter(token);
        });
    }

    private void redoReview(String id, String token, String actor, String message) {
        transactions.executeWithoutResult(tx -> {
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET status = 'PENDING', sync_phase = NULL, remote_id = NULL,
                      sync_lease = NULL, sync_token = NULL, sync_error = :error, revision = revision + 1, updated_at = :now
                    WHERE id = :id AND status = 'SYNCING' AND sync_token = :token
                    """).param("id", id).param("error", message).param("now", store.now()).param("token", token).update());
            store.event("KNOWLEDGE", id, "SYNC_REVIEW_STALE", actor, message);
            reviews.releaseWriter(token);
        });
    }
}
