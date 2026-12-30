package com.medcollect;

import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import com.medcollect.CollectionSettings.OutputLanguage;

import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class KnowledgeWorkflow {
    static final String AUTO_CLASSIFIED = "AUTO_CLASSIFIED";
    private final Store store;
    private final TemplateProfiles templates;
    private final ModelService model;
    private final CollectionSettings collectionSettings;
    private final DocumentReader reader;
    private final PdfOcr pdfOcr;
    private final KnowledgeEvidence evidence;
    private final ObjectMapper json;
    private final CdssClient cdss;
    private final BusinessDictionaries dictionaries;
    private final TransactionTemplate transactions;
    private final List<String> manualHosts;

    record Detail(String id, String materialId, String title, String typeCode, String knowledgeClass,
                  String summary, KnowledgeTemplates.Schema schema, Map<String, String> fields,
                  Map<String, List<String>> relations, KnowledgeStatus status, int revision, String modelName,
                  long createdAt, long updatedAt, String remoteId, String remoteUrl, String syncPhase,
                  Long syncLease, String syncError, String updateTargetId, OutputLanguage parseLanguage) {}

    KnowledgeWorkflow(Store store, TemplateProfiles templates, ModelService model, DocumentReader reader, KnowledgeEvidence evidence,
                      ObjectMapper json, CdssClient cdss, TransactionTemplate transactions, BusinessDictionaries dictionaries, AppSettings settings,
                      CollectionSettings collectionSettings, PdfOcr pdfOcr) {
        this.store = store;
        this.templates = templates;
        this.model = model;
        this.collectionSettings = collectionSettings;
        this.reader = reader;
        this.pdfOcr = pdfOcr;
        this.evidence = evidence;
        this.json = json;
        this.cdss = cdss;
        this.dictionaries = dictionaries;
        this.transactions = transactions;
        manualHosts = (settings.manualSourceHosts()==null ? List.<String>of() : settings.manualSourceHosts()).stream().map(Support::trim).filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(Locale.ROOT)).toList();
    }

    enum ReviewQueue { REVIEW, DELIVERY, EDIT, RECORDS }

    Page<KnowledgeList> list(String query, KnowledgeStatus status, String materialId, String human, String sync,
                             String subjectId, String submission, String publication, String classificationId,
                             String typeCode, String knowledgeClass, ReviewQueue queue, boolean includeHistory, int page, int size) {
        return list(query, status, materialId, human, sync, subjectId, submission, publication, classificationId,
                typeCode, knowledgeClass, queue, includeHistory, page, size, false);
    }

    Page<KnowledgeList> forMaterial(String materialId, boolean archived) {
        return list(null, null, materialId, null, null, null, null, null, null, null, null, null, true, 1, 20, archived);
    }

    record Sibling(String id, String title, KnowledgeStatus status, int revision) {}
    private record DraftPosition(String materialId, long createdAt) {}
    Page<Sibling> siblings(String id, Integer requestedPage) {
        var draft = store.db().sql("""
                SELECT COALESCE(m.merged_into_id,m.id) material_id,k.created_at
                FROM mc_knowledge k JOIN mc_material m ON m.id=k.material_id WHERE k.id=:id
                """).param("id",id)
                .query(DraftPosition.class).optional().orElseThrow(()->missing("知识稿件不存在"));
        String from = "FROM mc_knowledge WHERE " + ORIGINAL_GROUP;
        var params = Map.of("material",draft.materialId());
        int page = requestedPage == null ? 1 + store.db().sql("SELECT COUNT(*) "+from+
                " AND (created_at>:created OR (created_at=:created AND id<:id))")
                .params(params).param("created",draft.createdAt()).param("id",id).query(Integer.class).single()/20 : requestedPage;
        return store.page("id,title,status,revision",from,"created_at DESC,id",params,page,20,Sibling.class);
    }

    private Page<KnowledgeList> list(String query, KnowledgeStatus status, String materialId, String human, String sync,
                                     String subjectId, String submission, String publication, String classificationId,
                                     String typeCode, String knowledgeClass, ReviewQueue queue, boolean includeHistory,
                                     int page, int size, boolean archived) {
        Map<String, Object> filters = new HashMap<>();
        String from = """
                FROM mc_knowledge k JOIN mc_material origin ON origin.id=k.material_id
                JOIN mc_material m ON m.id=COALESCE(origin.merged_into_id,origin.id) WHERE m.archived_at
                """
                + (archived ? "IS NOT NULL" : "IS NULL");
        if (queue != null) from += switch (queue) {
            case REVIEW -> " AND k.status='PENDING'";
            case DELIVERY -> " AND k.status IN ('APPROVED','SYNCING','SYNC_FAILED')";
            case EDIT -> " AND k.status IN ('DRAFT','RETURNED')";
            case RECORDS -> " AND k.status IN ('SYNCED','REFERENCE_ONLY','SYNC_DECLINED')";
        };
        if (queue == ReviewQueue.RECORDS && !includeHistory) from += """
                 AND (k.status <> 'SYNCED' OR k.remote_id IS NULL OR k.sync_phase='SKIPPED' OR NOT EXISTS (
                    SELECT 1 FROM mc_knowledge newer JOIN mc_material original ON original.id=newer.material_id
                    WHERE newer.remote_id=k.remote_id AND newer.status='SYNCED' AND original.archived_at IS NULL
                      AND COALESCE(newer.sync_phase, '-') <> 'SKIPPED'
                      AND (newer.updated_at>k.updated_at OR (newer.updated_at=k.updated_at AND newer.id<k.id))
                 ))
                """;
        if (!trim(query).isBlank()) {
            from += " AND (INSTR(LOWER(k.title), :q) > 0 OR INSTR(LOWER(m.title), :q) > 0)";
            filters.put("q", query.strip().toLowerCase(Locale.ROOT));
        }
        if (status != null) {
            from += " AND k.status = :status";
            filters.put("status", status.name());
        }
        if (!trim(materialId).isBlank()) {
            from += " AND (k.material_id=:material OR m.id=:material)";
            filters.put("material", materialId);
        }
        if (!trim(classificationId).isBlank()) {
            from += """
                     AND EXISTS (SELECT 1 FROM mc_material_class a JOIN mc_classification c ON c.id=a.class_id
                        WHERE a.material_id=m.id AND (c.id=:classification OR c.parent_id=:classification))
                    """;
            filters.put("classification", classificationId);
        }
        if (!trim(typeCode).isBlank()) {
            from += " AND k.type_code=:typeCode";
            filters.put("typeCode", typeCode);
        }
        if (!trim(knowledgeClass).isBlank()) {
            from += " AND k.knowledge_class=:knowledgeClass";
            filters.put("knowledgeClass", knowledgeClass);
        }
        from += Classifications.subjectScope("m.id", subjectId, filters);
        if ("SUBMITTED".equals(submission)) from += " AND k.status <> 'DRAFT'";
        if ("UNSUBMITTED".equals(submission)) from += " AND k.status = 'DRAFT'";
        if ("PUBLISHED".equals(publication)) from += " AND k.status = 'SYNCED' AND k.business_release = '1'";
        if ("UNPUBLISHED".equals(publication)) from += " AND (k.remote_id IS NULL OR k.business_release IN ('0','2'))";
        if ("UNKNOWN".equals(publication)) from += " AND k.remote_id IS NOT NULL AND k.business_release IS NULL";
        if ("EDITABLE".equals(human)) {
            from += " AND k.status IN ('DRAFT','RETURNED')";
        } else if ("REVIEWED".equals(human)) {
            from += " AND k.status IN ('APPROVED','SYNCING','SYNC_FAILED','SYNCED','RETURNED','SYNC_DECLINED')";
        } else if ("UNREVIEWED".equals(human)) {
            from += " AND k.status IN ('PENDING','DRAFT','REFERENCE_ONLY')";
        } else if (!trim(human).isBlank()) {
            from += " AND (CASE WHEN k.status IN ('DRAFT','PENDING','RETURNED','REFERENCE_ONLY','SYNC_DECLINED') THEN k.status ELSE 'APPROVED' END) = :human";
            filters.put("human", human);
        }
        if ("READY".equals(sync)) {
            from += " AND k.status = 'APPROVED'";
        } else if (!trim(sync).isBlank()) {
            from += " AND (CASE WHEN k.sync_phase = 'SKIPPED' THEN 'SKIPPED' WHEN k.status IN"
                    + " ('SYNCING','SYNCED','SYNC_FAILED','REFERENCE_ONLY','SYNC_DECLINED') THEN k.status ELSE 'UNSYNCED' END) = :sync";
            filters.put("sync", sync);
        }
        String order = "k.updated_at DESC, k.id";
        var selected = store.page("k.id", from, order, filters, page, size, String.class);
        if (selected.rows().isEmpty()) return new Page<>(List.of(), selected.total(), selected.page(), selected.size());
        String columns = """
                k.id, m.id material_id, m.title material_title, k.title, k.type_code, k.knowledge_class, k.status, k.revision, k.updated_at, k.remote_id, k.sync_phase, k.business_release,
                (SELECT MAX(v.version_no) FROM mc_sync_version v WHERE v.knowledge_id = k.id) version_no,
                (SELECT e.actor FROM mc_event e WHERE e.entity_type = 'KNOWLEDGE' AND e.entity_id = k.id
                  AND e.action IN ('APPROVED','RETURNED','SYNC_DECLINED') ORDER BY e.occurred_at DESC, e.id DESC FETCH FIRST 1 ROW ONLY) reviewer,
                (SELECT MAX(e.occurred_at) FROM mc_event e WHERE e.entity_type = 'KNOWLEDGE' AND e.entity_id = k.id
                  AND e.action IN ('APPROVED','RETURNED','SYNC_DECLINED')) reviewed_at,
                COALESCE(ar.reviewed_at, (SELECT MAX(e.occurred_at) FROM mc_event e WHERE e.entity_type = 'KNOWLEDGE' AND e.entity_id = k.id
                  AND e.action = 'AI_REVIEW')) ai_reviewed_at,
                ar.recommendation ai_recommendation, ar.draft_revision ai_review_revision,
                CASE WHEN k.status <> 'SYNCED' THEN NULL WHEN k.sync_phase = 'SKIPPED' THEN 'SKIP'
                  ELSE COALESCE((SELECT v.operation FROM mc_sync_version v WHERE v.knowledge_id = k.id
                          ORDER BY v.version_no DESC, v.id DESC FETCH FIRST 1 ROW ONLY),
                    (SELECT MAX('CREATE') FROM mc_event e WHERE e.entity_type = 'KNOWLEDGE' AND e.entity_id = k.id AND e.action = 'SYNC_CREATED'))
                  END delivered_operation
                """;
        // Read version and review information only for the selected page.
        var rows = store.db().sql("SELECT " + columns + """
                 FROM mc_knowledge k JOIN mc_material origin ON origin.id=k.material_id
                   JOIN mc_material m ON m.id=COALESCE(origin.merged_into_id,origin.id)
                   LEFT JOIN mc_knowledge_ai_review ar ON ar.knowledge_id = k.id WHERE k.id IN (:ids) ORDER BY
                """ + order).param("ids",selected.rows()).query(KnowledgeList.class).list();
        return new Page<>(rows, selected.total(), selected.page(), selected.size());
    }

    record ParsePlan(Material material, DraftInput request, KnowledgeTemplates.Schema schema,
                     List<KnowledgeTemplates.ClassChoice> classChoices, OutputLanguage language) {
        String targetKey() { return request.target() == null ? null : request.target().key(); }
        String classKey() { return request.autoClass() ? "AUTO" : request.knowledgeClass(); }
        String languageValue() { return language == null ? null : language.name(); }
    }

    ParsePlan prepareParse(Material material, DraftInput request, OutputLanguage language) {
        store.requireUnmerged(material);
        requireSource(material,request.typeCode());
        if (material.status() != MaterialStatus.APPROVED) throw conflict("请先完成原文审核");
        templates.availableForCollection(request.typeCode());
        String selectedClass = trim(request.knowledgeClass());
        if (request.autoClass() && (!request.useAi() || !selectedClass.isEmpty())) {
            throw bad("自动匹配子类需要选择模型解析并留空手选子类");
        }
        if (selectedClass.isEmpty() && request.useAi()) selectedClass = nativeClass(material,request.typeCode());
        var choices = request.useAi() && selectedClass.isEmpty() ? templates.modelClasses(request.typeCode())
                : List.<KnowledgeTemplates.ClassChoice>of();
        boolean automatic = selectedClass.isEmpty() && (request.autoClass() || !choices.isEmpty());
        var schema = automatic ? templates.unclassified(request.typeCode()) : templates.draftSchema(request.typeCode(),selectedClass);
        var target = request.target();
        if (target != null && !schema.category().relations().contains(target.relation())) {
            throw bad("该知识模板不支持所选字典");
        }
        String classCode = trim(schema.knowledgeClass()).isEmpty() ? null : schema.knowledgeClass();
        return new ParsePlan(material, new DraftInput(request.typeCode(), classCode, request.useAi(),
                request.requestId(), request.reuseExisting(), target, automatic), schema, choices,
                request.useAi() ? OutputLanguage.fromSaved(language) : null);
    }

    Detail create(String materialId, DraftInput request, String actor) {
        var plan = prepareParse(store.material(materialId), request, collectionSettings.outputLanguage());
        String id = request.requestId() == null ? id() : request.requestId().toString();
        if (request.requestId() != null) {
            Detail existing = existingDraft(id, plan);
            if (existing != null) return existing;
        }
        String attempt = id();
        var target = resolveParseTarget(plan.schema(), request.target());
        String reusable = claimParse(plan, attempt);
        if (reusable != null) return detail(reusable);
        try {
            return generate(plan, id, actor, target, result -> {
                changed(store.db().sql("""
                        UPDATE mc_parse_attempt SET state='COMPLETED', finished_at=:now
                        WHERE id=:id AND started_at>:since
                        """).param("now",store.now()).param("id",attempt)
                        .param("since",store.now() - MaterialService.PARSE_TIMEOUT).update());
            });
        } catch (RuntimeException e) {
            finishParse(attempt,"FAILED");
            throw e;
        }
    }

    void runQueuedParse(String materialId, DraftInput request, OutputLanguage language, String actor, Consumer<String> finish) {
        var plan = prepareParse(store.material(materialId), request, language);
        String id = request.requestId().toString();
        boolean recovered = transactions.execute(tx -> {
            store.lockActiveMaterial(materialId);
            Detail existing = existingDraft(id, plan);
            String result = existing == null ? reusableDraft(plan) : existing.id();
            if (result == null) return false;
            finish.accept(result);
            return true;
        });
        if (!recovered) {
            var target = resolveParseTarget(plan.schema(), request.target());
            generate(plan, id, actor, target, finish);
        }
    }

    private BusinessCatalog.Option resolveParseTarget(KnowledgeTemplates.Schema schema, DraftTarget target) {
        if (target == null) return null;
        if (!schema.category().relations().contains(target.relation())) throw bad("该知识模板不支持所选字典");
        var options = dictionaries.resolve(schema.category().code(),target.relation(),List.of(target.value()),true);
        if (options.size() != 1) throw bad("所选解析对象在业务字典中不存在或已停用");
        return options.getFirst();
    }

    private ModelService.Analysis analyze(Material material, KnowledgeTemplates.Schema schema, DraftTarget selected,
                                          BusinessCatalog.Option target, List<KnowledgeTemplates.ClassChoice> choices, OutputLanguage language) {
        var scope = new ParseScope(trim(schema.knowledgeClass()),templates.className(schema),
                selected == null ? null : selected.relation(),target);
        var pdf = material.pdf() ? pdfOcr.forAnalysis(store.verifiedOriginal(material),material.sha256(),scope) : null;
        String original = material.pdf() ? "" : trim(store.extractedText(material));
        if (original.isBlank() && (pdf == null || pdf.excerpts().isEmpty()) && trim(material.sourceAbstract()).isBlank()) {
            throw bad("未取得可读文字，请核验原件或手工录入摘要");
        }
        return model.analyze(material,schema,original,scope,pdf,choices,language);
    }

    Detail reparseRevision(String id, int revision, String actor) {
        Knowledge knowledge = store.knowledge(id);
        if (knowledge.status() != KnowledgeStatus.DRAFT || knowledge.updateTargetId() == null) {
            throw conflict("仅采集系统原业务 ID 的待编辑修订稿可重新解析");
        }
        Material material = store.requireActive(store.material(knowledge.materialId()));
        if (material.status() != MaterialStatus.APPROVED) throw conflict("请先完成原文审核");
        var schema = schema(knowledge);
        var selected = DraftTarget.fromKey(knowledge.parseTargetKey());
        var language = collectionSettings.outputLanguage();
        var analysis = analyze(material,schema,selected,resolveParseTarget(schema,selected),List.of(),language);
        Map<String, String> parsedFields = validateFields(material, schema, analysis.fields());
        String originalCitation = trim(fields(knowledge).get(KnowledgeText.SOURCE));
        var citation = originalCitation.isBlank() ? analysis.citation() : KnowledgeCitations.EMPTY;
        if (!originalCitation.isBlank()) parsedFields.put(KnowledgeText.SOURCE, originalCitation);
        addCitation(parsedFields, citation);
        var separated = KnowledgeText.separate(analysis.summary(), parsedFields, material);
        return transactions.execute(tx -> {
            store.lockActiveMaterial(material.id());
            Knowledge current = store.knowledge(id);
            if (current.status() != KnowledgeStatus.DRAFT || current.revision() != revision
                    || !knowledge.updateTargetId().equals(current.updateTargetId())) {
                throw conflict("修订稿已发生变化，请重新打开后再解析");
            }
            changed(store.db().sql("""
                    UPDATE mc_knowledge SET title=:title, summary=:summary, fields_json=:fields,
                      model_name=:model, parse_language=:language, revision=revision+1, updated_at=:now
                    WHERE id=:id AND revision=:revision AND status='DRAFT'
                    """).param("title", limit(analysis.title(),100)).param("summary",separated.summary(),Types.CLOB)
                    .param("fields",model.write(separated.fields()),Types.CLOB).param("model",analysis.model())
                    .param("language",language.name())
                    .param("now",store.now()).param("id",id).param("revision",revision).update());
            store.event("KNOWLEDGE",id,"REVISION_REPARSED",actor,analysis.model());
            evidence.generated(id,actor,revision+1,analysis.evidence(),material.pdf());
            evidence.generatedCitation(id,actor,citation,separated);
            return detail(id);
        });
    }

    private static final String SAME_PARSE_TARGET = """
            type_code=:type AND (class_code=:category OR (class_code IS NULL AND :category IS NULL))
            AND (parse_target_key=:target OR (parse_target_key IS NULL AND :target IS NULL))
            """;

    private MapSqlParameterSource parseKey(ParsePlan plan) {
        return new MapSqlParameterSource().addValue("material", plan.material().id())
                .addValue("type", plan.request().typeCode()).addValue("category", plan.classKey(), Types.VARCHAR)
                .addValue("target", plan.targetKey(), Types.VARCHAR).addValue("language", plan.languageValue(), Types.VARCHAR);
    }

    private static final String AUTO_RESULT = """
            EXISTS (SELECT 1 FROM mc_event e WHERE e.entity_type='KNOWLEDGE' AND e.entity_id=k.id AND e.action='AUTO_CLASSIFIED')
            """;
    private static final String CLASS_RESULT = "(knowledge_class=:category OR (knowledge_class IS NULL AND :category IS NULL))";
    private static final String ORIGINAL_GROUP = """
            (material_id=:material OR material_id IN (SELECT id FROM mc_material WHERE merged_into_id=:material))
            """;

    private String reusableDraft(ParsePlan plan) {
        if (!plan.request().reuseExisting()) return null;
        String sameLanguage = plan.language() == null ? "" : "AND COALESCE(k.parse_language, 'CHINESE')=:language";
        return store.db().sql("""
                SELECT k.id FROM mc_knowledge k WHERE %s AND type_code=:type
                AND %s
                AND (parse_target_key=:target OR (parse_target_key IS NULL AND :target IS NULL))
                %s
                ORDER BY created_at DESC, id DESC FETCH FIRST 1 ROW ONLY
                """.formatted(ORIGINAL_GROUP, plan.request().autoClass() ? AUTO_RESULT : CLASS_RESULT, sameLanguage))
                .paramSource(parseKey(plan)).query(String.class).optional().orElse(null);
    }

    record ActiveParse(String id, Long queuedAt, OutputLanguage parseLanguage) {}
    ActiveParse activeParse(ParsePlan plan) {
        return store.db().sql("""
                SELECT id, queued_at, parse_language FROM mc_parse_attempt WHERE material_id=:material
                AND (state='QUEUED' OR (state='RUNNING' AND started_at>:since))
                AND (type_code IS NULL OR (%s)) ORDER BY started_at, id FETCH FIRST 1 ROW ONLY
                """.formatted(SAME_PARSE_TARGET))
                .paramSource(parseKey(plan).addValue("since", store.now() - MaterialService.PARSE_TIMEOUT))
                .query(ActiveParse.class).optional().orElse(null);
    }

    private String claimParse(ParsePlan plan, String attempt) {
        return transactions.execute(tx -> {
            store.lockUnmergedMaterial(plan.material().id());
            String reusable = reusableDraft(plan);
            if (reusable != null) return reusable;
            if (activeParse(plan) != null) throw conflict("该解析对象正在处理，请稍后查看结果");
            store.db().sql("""
                    INSERT INTO mc_parse_attempt (id, material_id, type_code, class_code, parse_target_key, parse_language, state, started_at)
                    VALUES (:id, :material, :type, :category, :target, :language, 'RUNNING', :now)
                    """).paramSource(parseKey(plan).addValue("id",attempt).addValue("now",store.now())).update();
            return null;
        });
    }

    private void finishParse(String attempt,String state) {
        store.db().sql("UPDATE mc_parse_attempt SET state=:state, finished_at=:now WHERE id=:id")
                .param("state",state).param("now",store.now()).param("id",attempt).update();
    }

    private Detail generate(ParsePlan plan, String id, String actor, BusinessCatalog.Option target, Consumer<String> finish) {
        var material = plan.material();
        var request = plan.request();
        var schema = plan.schema();
        String materialId = material.id();
        String title = limit(target == null ? material.title() : target.name(), 100);
        String summary = target == null ? material.sourceAbstract() : "";
        String modelName = null;
        List<PdfAnalysis.Excerpt> excerpts = List.of();
        var fields = new LinkedHashMap<String,String>();
        var suggestedCitation = KnowledgeCitations.EMPTY;
        ModelService.Classification classification = null;
        if (request.useAi()) {
            var choices = plan.classChoices();
            // These selections affect either the template fields or which original sections can support the draft.
            if (!choices.isEmpty() && ("24".equals(request.typeCode()) || ("1".equals(request.typeCode()) && target != null))) {
                classification = suggestClass(material,schema.category(),choices,target == null ? null : target.name(),"");
                if (classification != null) schema = templates.schema(request.typeCode(),classification.code());
                choices = List.of();
            }
            var result = analyze(material,schema,request.target(),target,choices,plan.language());
            if (result.classification() != null) {
                classification = result.classification();
                schema = templates.schema(request.typeCode(),classification.code());
            }
            title = result.title();
            summary = result.summary();
            modelName = result.model();
            excerpts = result.evidence();
            fields.putAll(result.fields());
            suggestedCitation = result.citation();
            addCitation(fields, suggestedCitation);
        }
        var text = KnowledgeText.separate(summary, fields, material);
        long now = store.now();
        var links = new LinkedHashMap<String,List<String>>();
        if ("15_11".equals(request.typeCode())) links.put("nurseIds",List.of("11"));
        if (request.target() != null) links.put(request.target().relation(),List.of(request.target().value()));
        String targetKey = request.target() == null ? null : request.target().key();
        var params = new MapSqlParameterSource().addValue("id", id).addValue("material", materialId)
                .addValue("title", title).addValue("type", schema.category().code())
                .addValue("class", trim(schema.knowledgeClass()).isEmpty() ? null : schema.knowledgeClass(), Types.VARCHAR)
                .addValue("summary", text.summary(), Types.CLOB)
                .addValue("schema", model.write(schema), Types.CLOB).addValue("fields", model.write(text.fields()), Types.CLOB)
                .addValue("relations",model.write(links),Types.CLOB).addValue("target",targetKey,Types.VARCHAR)
                .addValue("language",plan.languageValue(),Types.VARCHAR)
                .addValue("model", modelName, Types.VARCHAR).addValue("now", now);
        String usedModel = modelName;
        var modelExcerpts = excerpts;
        var parsedCitation = suggestedCitation;
        var parsedClass = classification;
        try {
            return transactions.execute(tx -> {
                store.lockActiveMaterial(materialId);
                store.db().sql("""
                    INSERT INTO mc_knowledge (id, material_id, title, type_code, knowledge_class, summary, template_json,
                      fields_json, relations_json, status, revision, model_name, created_at, updated_at, parse_target_key, parse_language)
                    VALUES (:id, :material, :title, :type, :class, :summary, :schema,
                      :fields, :relations, 'DRAFT', 1, :model, :now, :now, :target, :language)
                    """).paramSource(params).update();
                store.event("KNOWLEDGE", id, usedModel == null ? "CREATED" : "PARSED", actor, usedModel);
                if (request.autoClass()) store.event("KNOWLEDGE",id,AUTO_CLASSIFIED,actor,parsedClass == null ? null : model.write(parsedClass));
                evidence.generated(id,actor,1,modelExcerpts,material.pdf());
                evidence.generatedCitation(id,actor,parsedCitation,text);
                finish.accept(id);
                return detail(id);
            });
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return transactions.execute(tx -> {
                store.lockActiveMaterial(materialId);
                Detail existing = existingDraft(id, plan);
                if (existing == null) throw e;
                finish.accept(id);
                return existing;
            });
        }
    }

    private void addCitation(Map<String, String> fields, KnowledgeCitations.Suggestion suggestion) {
        if (trim(fields.get(KnowledgeText.SOURCE)).isBlank() && !suggestion.citation().isBlank()) {
            fields.put(KnowledgeText.SOURCE, suggestion.citation());
        }
    }

    private Detail existingDraft(String id, ParsePlan plan) {
        var existing = store.db().sql("SELECT * FROM mc_knowledge WHERE id = :id").param("id", id)
                .query(Knowledge.class).optional();
        if (existing.isEmpty()) return null;
        Knowledge k = existing.get();
        boolean generatedByModel = !trim(k.modelName()).isBlank();
        boolean automatic = store.db().sql("SELECT COUNT(*) FROM mc_knowledge k WHERE id=:id AND " + AUTO_RESULT)
                .param("id",id).query(Integer.class).single() != 0;
        if (!k.materialId().equals(plan.material().id()) || !k.typeCode().equals(plan.request().typeCode())
                || !java.util.Objects.equals(k.parseTargetKey(),plan.targetKey()) || automatic != plan.request().autoClass()
                || (!automatic && !trim(k.knowledgeClass()).equals(trim(plan.schema().knowledgeClass())))
                || plan.request().useAi() != generatedByModel) {
            throw conflict("同一解析请求已用于其他原文或模板");
        }
        return detail(id);
    }

    private String nativeClass(Material material, String typeCode) {
        if (!"4.23 知识管理".equals(material.sourceName())) return "";
        String[] ref = trim(material.externalRef()).split(" ",2)[0].split(":",-1);
        return ref.length==4 && "CDSS".equals(ref[0]) && typeCode.equals(ref[1]) ? ref[3] : "";
    }

    Detail detail(String id) {
        Knowledge knowledge = store.knowledge(id);
        return new Detail(knowledge.id(), knowledge.materialId(), knowledge.title(), knowledge.typeCode(),
                knowledge.knowledgeClass(), knowledge.summary(), schema(knowledge), fields(knowledge), relations(knowledge),
                knowledge.status(), knowledge.revision(), knowledge.modelName(), knowledge.createdAt(), knowledge.updatedAt(),
                knowledge.remoteId(), knowledge.remoteId() == null ? null : cdss.previewUrl(knowledge.remoteId()),
                knowledge.syncPhase(), knowledge.syncLease(), knowledge.syncError(), knowledge.updateTargetId(), knowledge.parseLanguage());
    }

    @Transactional
    Detail edit(String id, DraftEdit input, String actor) {
        Knowledge knowledge = store.knowledge(id);
        Material material = store.lockActiveMaterial(knowledge.materialId());
        List<Integer> pages = checkedPages(material, input.evidencePages());
        var selectedSchema = schema(knowledge);
        if (input.knowledgeClass() != null && !trim(knowledge.knowledgeClass()).equals(trim(input.knowledgeClass()))) {
            if (!classificationEditable(knowledge,material)) throw conflict("稿件须沿用原业务知识类别");
            selectedSchema = templates.schema(knowledge.typeCode(), requireText(input.knowledgeClass(),"请选择知识类别"));
        }
        Map<String, String> cleanFields = validateFields(material, selectedSchema,
                input.fields() == null ? Map.of() : input.fields());
        var text = KnowledgeText.separate(input.summary(), cleanFields, material);
        var cleanRelations = validateRelations(selectedSchema.category(),
                input.relations() == null ? Map.of() : input.relations());
        var target = DraftTarget.fromKey(knowledge.parseTargetKey());
        if (target != null && !cleanRelations.getOrDefault(target.relation(),List.of()).contains(target.value()))
            throw bad("请保留当前稿件的解析对象。如需更换项目，可从原文另选字典对象解析");
        if (cdss.configured()) dictionaries.validate(selectedSchema,cleanFields,cleanRelations,false);
        changed(store.db().sql("""
                UPDATE mc_knowledge SET title = :title, summary = :summary, fields_json = :fields,
                  knowledge_class = :classCode, template_json = :schema, relations_json = :relations, revision = revision + 1, updated_at = :now
                WHERE id = :id AND revision = :revision AND status IN ('DRAFT', 'RETURNED')
                """).param("title", input.title().strip()).param("summary", text.summary(), Types.CLOB)
                .param("fields", model.write(text.fields()), Types.CLOB).param("relations", model.write(cleanRelations), Types.CLOB)
                .param("classCode",selectedSchema.knowledgeClass(),Types.VARCHAR).param("schema",model.write(selectedSchema),Types.CLOB)
                .param("now", store.now()).param("id", id).param("revision", input.revision()).update());
        store.event("KNOWLEDGE", id, "EDITED", actor, null);
        if (pages != null && material.pdf()) evidence.revised(id,actor,pages);
        return detail(id);
    }

    KnowledgeCitations.Suggestion citationSuggestion(String id) {
        Knowledge knowledge = store.knowledge(id);
        Material material = store.requireActive(store.material(knowledge.materialId()));
        var registered = KnowledgeCitations.suggest(material, List.of());
        if (!registered.citation().isBlank() || !material.pdf()) return registered;
        return reader.pdfCitation(material, store.verifiedOriginal(material));
    }

    boolean classificationEditable(Knowledge draft, Material material) {
        if (material.archivedAt() != null || draft.updateTargetId() != null || draft.remoteId() != null
                || !nativeClass(material,draft.typeCode()).isEmpty()) return false;
        return draft.status() == KnowledgeStatus.DRAFT || draft.status() == KnowledgeStatus.RETURNED
                || (draft.status() == KnowledgeStatus.PENDING && !"24".equals(draft.typeCode()));
    }

    ModelService.Classification classificationSuggestion(String id, int revision) {
        Knowledge draft = store.knowledge(id);
        Material material = store.requireActive(store.material(draft.materialId()));
        if (draft.revision() != revision || !classificationEditable(draft,material)) {
            throw conflict("稿件状态或版本已变更，请刷新后核对知识子类");
        }
        var schema = schema(draft);
        var choices = templates.modelClasses(draft.typeCode());
        var selected = DraftTarget.fromKey(draft.parseTargetKey());
        var target = selected == null ? null : resolveParseTarget(schema,selected);
        return suggestClass(material,schema.category(),choices,target == null ? null : target.name(),draft.summary());
    }

    private ModelService.Classification suggestClass(Material material, KnowledgeTemplates.Category category,
                                                    List<KnowledgeTemplates.ClassChoice> choices, String targetName, String summary) {
        if (choices.isEmpty()) return null;
        String original = material.pdf() ? pdfOcr.text(store.verifiedOriginal(material),material.sha256(),4,8_000)
                : store.extractedText(material);
        return model.classify(material,category,original,targetName,summary,choices);
    }

    @Transactional
    Detail reviewEvidence(String id, ReviewEvidence input, String actor) {
        Knowledge observed = store.knowledge(id);
        Material material = store.lockActiveMaterial(observed.materialId());
        Knowledge draft = store.knowledge(id);
        if (draft.status() != KnowledgeStatus.PENDING || draft.revision() != input.revision()) {
            throw conflict("仅可补录当前待审核版本的出处和页码，请刷新后重试");
        }
        var values = new LinkedHashMap<>(fields(draft));
        List<Integer> pages = checkedPages(material, input.evidencePages());
        String citation = input.citation() == null ? trim(values.get(KnowledgeText.SOURCE)) : trim(input.citation());
        boolean citationChanged = !citation.equals(trim(values.get(KnowledgeText.SOURCE)));
        String classCode = input.knowledgeClass() == null ? draft.knowledgeClass() : trim(input.knowledgeClass());
        boolean classChanged = !trim(classCode).equals(trim(draft.knowledgeClass()));
        if (!citationChanged && !classChanged && pages == null) return detail(id);
        String schemaJson = draft.templateJson();
        if (classChanged) {
            if (!classificationEditable(draft,material)) throw conflict("当前稿件须沿用原业务知识类别");
            var current = templates.schema(draft.typeCode(),requireText(classCode,"请选择目标知识子类"));
            schemaJson = model.write(current);
        }
        if (citation.isBlank()) values.remove(KnowledgeText.SOURCE);
        else values.put(KnowledgeText.SOURCE, citation);
        changed(store.db().sql("""
                UPDATE mc_knowledge SET fields_json=:fields, knowledge_class=:classCode, template_json=:schema,
                  revision=revision+1, updated_at=:now
                WHERE id=:id AND revision=:revision AND status='PENDING'
                """).param("fields",model.write(values),Types.CLOB).param("id",id)
                .param("classCode",classCode,Types.VARCHAR).param("schema",schemaJson,Types.CLOB)
                .param("revision",input.revision()).param("now",store.now()).update());
        if (classChanged) store.event("KNOWLEDGE",id,"REVIEW_CLASS_CHANGED",actor,
                DocumentReader.withDefault(draft.knowledgeClass(),"未分配")+" → "+classCode);
        if (citationChanged) store.event("KNOWLEDGE",id,"REVIEW_CITATION_EDITED",actor,citation);
        if (pages != null && material.pdf()) evidence.revised(id,actor,pages);
        return detail(id);
    }

    private List<Integer> checkedPages(Material material, List<Integer> input) {
        if (input == null) return null;
        var pages = input.stream().distinct().sorted().toList();
        if (!pages.isEmpty() && (!material.pdf() || pages.getLast() > reader.pdfPageCount(store.verifiedOriginal(material)))) {
            throw bad("依据页码超出原件的 PDF 范围");
        }
        return pages;
    }

    @Transactional
    void removeUnsubmittedDraft(String id, int revision, String reason, String actor) {
        String note = requireText(reason, "请填写移除原因");
        Knowledge observed = store.knowledge(id);
        store.lockActiveMaterial(observed.materialId());
        store.db().sql("SELECT id FROM mc_knowledge WHERE id=:id FOR UPDATE").param("id", id)
                .query(String.class).optional().orElseThrow(() -> missing("知识稿件不存在"));
        Knowledge current = store.knowledge(id);
        if (current.revision() != revision) throw conflict("知识稿件已变更，请刷新后核对");
        if (current.status() != KnowledgeStatus.DRAFT || current.remoteId() != null || current.syncPhase() != null
                || current.updateTargetId() != null) {
            throw conflict("仅可移除尚未提交审核、没有业务主键和同步记录的新草稿");
        }
        long versions = store.db().sql("SELECT COUNT(*) FROM mc_sync_version WHERE knowledge_id=:id")
                .param("id", id).query(Long.class).single();
        if (versions > 0) throw conflict("此稿件已有业务版本记录，不能移除");
        store.db().sql("DELETE FROM mc_knowledge_ai_review WHERE knowledge_id=:id")
                .param("id", id).update();
        store.db().sql("DELETE FROM mc_sync_review WHERE knowledge_id=:id AND approved_at IS NULL")
                .param("id", id).update();
        changed(store.db().sql("""
                DELETE FROM mc_knowledge WHERE id=:id AND revision=:revision AND status='DRAFT'
                  AND remote_id IS NULL AND sync_phase IS NULL AND update_target_id IS NULL
                """).param("id", id).param("revision", revision).update());
        store.event("MATERIAL", current.materialId(), "KNOWLEDGE_DRAFT_REMOVED", actor,
                current.title() + " · " + note);
    }

    @Transactional
    Detail submit(String id, int revision, String actor) {
        Knowledge existing = store.knowledge(id);
        Material material = store.lockApprovalMaterial(existing.materialId());
        existing = store.knowledge(id);
        if (existing.revision() == revision && duplicateDraft(existing) != null)
            throw conflict("同一原文已有内容和字典关联一致的审核稿，请打开已有稿件");
        requireText(existing.summary(), "请填写摘要后再提交审核");
        var schema = schema(existing);
        if (schema.category().classRequired() && trim(existing.knowledgeClass()).isBlank()) {
            throw bad("请核对并选择业务知识子类后再提交审核");
        }
        requireManualQuality(existing, material);
        validateBusinessValues(existing,false);
        if (!material.pdf() && !schema.rules().isEmpty()) {
            var values = fields(existing);
            for (var field : schema.fields()) {
                var rule = schema.rules().get(field.id());
                if (rule != null && rule.required() && !field.id().equals(schema.summaryKey())) {
                    requireText(values.get(field.id()), "请填写必填模板字段：" + field.label());
                }
            }
        }
        Detail next = transition(id, revision, "('DRAFT', 'RETURNED')", KnowledgeStatus.PENDING, actor, null);
        carryForwardAiReview(id, revision, next.revision());
        return next;
    }

    private void carryForwardAiReview(String id, int fromRevision, int toRevision) {
        var existing = store.db().sql("SELECT result_json FROM mc_knowledge_ai_review WHERE knowledge_id = :id AND draft_revision = :prev")
                .param("id", id).param("prev", fromRevision).query(String.class).optional();
        if (existing.isEmpty()) return;
        var current = model.read(existing.get(), ModelService.ReviewAdvice.class);
        var updated = new ModelService.ReviewAdvice(current.model(), current.recommendation(), current.conclusion(),
                current.items(), current.findings(), current.quotes(), toRevision, current.actor(), current.reviewedAt());
        store.db().sql("UPDATE mc_knowledge_ai_review SET draft_revision = :next, result_json = :json WHERE knowledge_id = :id AND draft_revision = :prev")
                .param("next", toRevision).param("json", model.write(updated), Types.CLOB)
                .param("id", id).param("prev", fromRevision).update();
    }

    record DuplicateDraft(String id, String title, KnowledgeStatus status) {}

    DuplicateDraft duplicateDraft(Knowledge draft) {
        if ((draft.status() != KnowledgeStatus.DRAFT && draft.status() != KnowledgeStatus.RETURNED)
                || draft.remoteId() != null || draft.updateTargetId() != null || trim(draft.summary()).isEmpty()) return null;
        var candidates = store.db().sql("""
                SELECT * FROM mc_knowledge WHERE %s AND id<>:id AND type_code=:type
                    AND (knowledge_class=:category OR (knowledge_class IS NULL AND :category IS NULL))
                    AND (parse_target_key=:target OR (parse_target_key IS NULL AND :target IS NULL))
                    AND status IN ('PENDING','APPROVED','SYNCING','SYNC_FAILED','SYNCED')
                ORDER BY CASE WHEN status='PENDING' THEN 1 ELSE 0 END, updated_at DESC, id
                """.formatted(ORIGINAL_GROUP)).param("material", store.material(draft.materialId()).libraryId()).param("id", draft.id()).param("type", draft.typeCode())
                .param("category", draft.knowledgeClass(), Types.VARCHAR).param("target", draft.parseTargetKey(), Types.VARCHAR)
                .query(Knowledge.class).list();
        if (candidates.isEmpty()) return null;
        String title = CaptureIdentity.normalized(draft.title());
        String summary = CaptureIdentity.normalized(draft.summary());
        var content = comparableFields(draft);
        var scope = comparableRelations(draft);
        for (var candidate : candidates) {
            if (title.equals(CaptureIdentity.normalized(candidate.title())) && summary.equals(CaptureIdentity.normalized(candidate.summary()))
                    && content.equals(comparableFields(candidate)) && scope.equals(comparableRelations(candidate)))
                return new DuplicateDraft(candidate.id(), candidate.title(), candidate.status());
        }
        return null;
    }

    private Map<String, String> comparableFields(Knowledge draft) {
        var comparable = new HashMap<String, String>();
        fields(draft).forEach((key, value) -> {
            String normalized = CaptureIdentity.normalized(value);
            if (!normalized.isEmpty()) comparable.put(key, normalized);
        });
        return comparable;
    }

    private Map<String, java.util.Set<String>> comparableRelations(Knowledge draft) {
        var comparable = new HashMap<String, java.util.Set<String>>();
        relations(draft).forEach((key, values) -> {
            if (!values.isEmpty()) comparable.put(key, new java.util.HashSet<>(values));
        });
        return comparable;
    }

    @Transactional
    Detail decision(String id, Decision input, String actor, boolean metadataCorrection) {
        if (input.approved() && !metadataCorrection) {
            Knowledge knowledge = store.knowledge(id);
            Material material = store.material(knowledge.materialId());
            requireSource(material, knowledge.typeCode());
            requireManualQuality(knowledge, material);
        }
        String note = input.approved() ? trim(input.note()) : requireText(input.note(), "退回时请填写原因");
        return transition(id, input.revision(), "('PENDING')",
                input.approved() ? KnowledgeStatus.APPROVED : KnowledgeStatus.RETURNED, actor, note);
    }

    ModelService.ReviewAdvice aiReview(String id) {
        return store.db().sql("SELECT result_json FROM mc_knowledge_ai_review WHERE knowledge_id = :id")
                .param("id", id).query(String.class).optional()
                .map(raw -> model.read(raw, ModelService.ReviewAdvice.class))
                .orElse(null);
    }

    ModelService.ReviewAdvice preReview(String id, int revision, String actor) {
        Knowledge draft = store.knowledge(id);
        if (!java.util.Set.of(KnowledgeStatus.DRAFT, KnowledgeStatus.RETURNED, KnowledgeStatus.PENDING).contains(draft.status())
                || draft.revision() != revision) {
            throw conflict("仅当前草稿、退回或待审核版本的稿件可发起 AI 知识审核");
        }
        Material material = store.requireActive(store.material(draft.materialId()));
        String text = material.pdf() ? pdfOcr.text(store.verifiedOriginal(material), material.sha256(), 40, 42_000)
                : store.extractedText(material);
        long now = store.now();
        var result = model.review(draft, schema(draft), fields(draft), material, text, actor, now);
        String recommendationLabel = switch (result.recommendation()) {
            case PASS -> "建议通过";
            case REVISE -> "建议修改";
            case REJECT -> "建议退回";
        };
        transactions.executeWithoutResult(tx -> {
            Knowledge latest = store.knowledge(id);
            if (latest.revision() != revision) {
                throw conflict("稿件在 AI 审核期间已更新，请核对最新版本后重试");
            }
            String serialized = model.write(result);
            int updated = store.db().sql("""
                    UPDATE mc_knowledge_ai_review
                    SET draft_revision = :revision, recommendation = :rec, model_name = :model,
                        actor = :actor, reviewed_at = :now, result_json = :json
                    WHERE knowledge_id = :id
                    """).param("revision", revision).param("rec", result.recommendation().name())
                    .param("model", result.model()).param("actor", actor).param("now", now)
                    .param("json", serialized, Types.CLOB).param("id", id).update();
            if (updated == 0) {
                store.db().sql("""
                        INSERT INTO mc_knowledge_ai_review (knowledge_id, draft_revision, recommendation, model_name, actor, reviewed_at, result_json)
                        VALUES (:id, :revision, :rec, :model, :actor, :now, :json)
                        """).param("id", id).param("revision", revision).param("rec", result.recommendation().name())
                        .param("model", result.model()).param("actor", actor).param("now", now)
                        .param("json", serialized, Types.CLOB).update();
            }
            String summary = result.conclusion();
            if (!result.findings().isEmpty()) {
                summary = summary + " · " + String.join(" / ", result.findings());
            }
            store.event("KNOWLEDGE", id, "AI_REVIEW", actor,
                    limit("版本 " + revision + " · " + recommendationLabel + " · " + result.model() + " · " + summary, 1000));
        });
        return result;
    }

    @Transactional
    Detail reopen(String id, int revision, String note, String actor) {
        String reason = requireText(note, "请填写退回修改原因");
        store.lockActiveMaterial(store.knowledge(id).materialId());
        changed(store.db().sql("""
                UPDATE mc_knowledge SET status = 'RETURNED', revision = revision + 1, updated_at = :now,
                  sync_phase = NULL, sync_error = NULL WHERE id = :id AND revision = :revision
                  AND status IN ('APPROVED', 'SYNC_FAILED', 'REFERENCE_ONLY', 'SYNC_DECLINED')
                  AND remote_id IS NULL AND sync_phase IS NULL
                """).param("id", id).param("revision", revision).param("now", store.now()).update());
        store.db().sql("DELETE FROM mc_sync_review WHERE knowledge_id = :id").param("id", id).update();
        store.event("KNOWLEDGE", id, "RETURNED", actor, reason);
        return detail(id);
    }

    private Detail transition(String id, int revision, String from, KnowledgeStatus next, String actor, String note) {
        changed(store.db().sql("""
                UPDATE mc_knowledge SET status = :next, revision = revision + 1, updated_at = :now
                WHERE id = :id AND revision = :revision AND status IN
                """ + from).param("next", next.name()).param("now", store.now())
                .param("id", id).param("revision", revision).update());
        store.event("KNOWLEDGE", id, next.name(), actor, note);
        return detail(id);
    }

    void validateBusinessValues(Knowledge k,boolean fresh) {
        requireSource(store.material(k.materialId()),k.typeCode());
        if (cdss.configured()) dictionaries.validate(schema(k),fields(k),relations(k),fresh);
    }

    void requireSource(Material material,String type) {
        if (manualHosts.isEmpty() || !List.of("8-1","8-2").contains(type)) return;
        if (!allowedHost(material.sourceUrl()) || (!trim(material.fetchedUrl()).isEmpty() && !allowedHost(material.fetchedUrl()))) {
            throw conflict("说明书需要使用已核实的中国大陆发布机构原件，请核对来源网址");
        }
    }

    private boolean allowedHost(String url) {
        try {
            var uri=java.net.URI.create(trim(url));
            return uri.getHost()!=null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && manualHosts.contains(uri.getHost().toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) { return false; }
    }

    KnowledgeTemplates.Schema schema(Knowledge knowledge) {
        return model.read(knowledge.templateJson(), KnowledgeTemplates.Schema.class);
    }

    KnowledgeTemplates.Schema guideSchema(String knowledgeClass) {
        return templates.schema("17", knowledgeClass);
    }

    Map<String, String> fields(Knowledge knowledge) {
        return read(knowledge.fieldsJson(), new TypeReference<>() {});
    }

    Map<String, List<String>> relations(Knowledge knowledge) {
        return read(knowledge.relationsJson(), new TypeReference<>() {});
    }

    private <T> T read(String input, TypeReference<T> type) {
        try {
            return json.readValue(input, type);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored workflow payload", e);
        }
    }

    private Map<String, String> validateFields(Material material, KnowledgeTemplates.Schema schema, Map<String, String> fields) {
        var accepted = new LinkedHashMap<String, String>();
        for (var field : schema.fields()) {
            if (field.id().equals(schema.summaryKey())) continue;
            if (material.pdf() && !KnowledgeText.SOURCE.equals(field.id())) continue;
            String value = trim(fields.get(field.id()));
            if (value.length() > 12000) throw bad(field.label() + "超过 12000 字符");
            if (!value.isBlank()) accepted.put(field.id(), value);
        }
        return accepted;
    }

    void requireManualQuality(Knowledge knowledge, Material material) {
        var issues = manualQualityIssues(knowledge.typeCode(), material, knowledge.summary(), fields(knowledge));
        if (!issues.isEmpty()) throw bad(issues.getFirst());
    }

    List<String> manualQualityIssues(String type, Material material, String summary, Map<String, String> fields) {
        if (!List.of("8-1", "8-2").contains(type)) return List.of();
        var issues = new ArrayList<String>();
        var text = KnowledgeText.separate(summary, fields, material);
        if (substantiveLength(text.summary()) < 80) {
            issues.add("医学摘要少于 80 个有效字符，请根据原件补充检查目的、适用范围和关键限制");
        }
        if (material.pdf()) return List.copyOf(issues);
        Map<String, String> values = text.fields();
        if (values.entrySet().stream().filter(entry -> !KnowledgeText.SOURCE.equals(entry.getKey()))
                .anyMatch(entry -> !trim(text.summary()).isBlank() && sameMedicalText(text.summary(), entry.getValue()))) {
            issues.add("摘要与模板字段内容重复，请分别概括总体用途和字段对应信息");
        }
        if ("8-1".equals(type)) {
            if (substantiveLength(values.get("sampleGather")) == 0) {
                issues.add("检验说明书缺少原件支持的标本采集要求");
            }
            if (substantiveLength(values.get("clinicalMean")) < 30) {
                issues.add("检验说明书的临床意义信息不足，请依据原件补充");
            }
            return List.copyOf(issues);
        }
        boolean hasClinicalContext = substantiveLength(values.get("clinicalMean")) >= 30
                || substantiveLength(values.get("indications")) >= 30;
        boolean hasProcedure = List.of("examMethod", "examProcess", "examPrepare", "mattersNeedAttention", "examPart")
                .stream().anyMatch(field -> substantiveLength(values.get(field)) >= 15);
        if (!hasClinicalContext || !hasProcedure) {
            issues.add("检查说明书需要有原件支持的临床意义或适应症，以及检查方法、过程或准备信息");
        }
        return List.copyOf(issues);
    }

    private int substantiveLength(String value) {
        String text = KnowledgeText.withoutWebAddresses(value).replaceAll("\\s+", "");
        return text.codePointCount(0, text.length());
    }

    private boolean sameMedicalText(String first, String second) {
        return KnowledgeText.withoutWebAddresses(first).replaceAll("[\\p{P}\\p{Z}\\s]+", "")
                .equals(KnowledgeText.withoutWebAddresses(second).replaceAll("[\\p{P}\\p{Z}\\s]+", ""));
    }

    private Map<String, List<String>> validateRelations(KnowledgeTemplates.Category category, Map<String, List<String>> relations) {
        var accepted = new LinkedHashMap<String, List<String>>();
        for (String key : category.relations()) {
            List<String> incoming = relations.get(key);
            if (incoming == null) continue;
            if (incoming.size() > 50 || incoming.stream().anyMatch(s -> trim(s).length() > 80)) {
                throw bad("字典关联最多 50 项，每项最多 80 字符");
            }
            List<String> ids = incoming.stream().map(Support::trim).filter(s -> !s.isBlank()).distinct().toList();
            if ("countyUseId".equals(key) && ids.size() > 1) throw bad("是否县用只能选择一个值");
            if (!ids.isEmpty()) accepted.put(key, ids);
        }
        if (category.code().equals("15_11") && !accepted.getOrDefault("nurseIds", List.of()).contains("11")) {
            throw bad("标本采集模板需要保留护理分类 ID 11");
        }
        if (category.code().equals("15") && accepted.getOrDefault("nurseIds", List.of()).contains("11")) {
            throw bad("护理分类 ID 11 请使用标本采集知识模板");
        }
        return accepted;
    }
}
