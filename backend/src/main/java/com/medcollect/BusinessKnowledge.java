package com.medcollect;

import static com.medcollect.Records.*;
import static com.medcollect.Support.*;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

@Component
class BusinessKnowledge {
    enum Operation { CREATE, UPDATE, SKIP, CHOOSE, REFERENCE_ONLY }
    private enum RevisionMode { STANDARD, REPLACE_CONTENT, RECLASSIFY_GUIDE, REVIEW_GUIDE }
    record Difference(String field, String before, String after) {}
    record Candidate(String id, String title, String knowledgeClass, String doi, String basis, String url, boolean collectorCreated) {}
    record ReferenceFile(String name, String url) {}
    record Reference(Candidate record, String category, String categoryName, String source, String summary,
                     String enabled, String publication, String version, String updatedAt, String managementUrl,
                     List<ReferenceFile> attachments) {}
    record Receipt(String remoteId, String url, String type, String childType, String knowledgeClass,
                   boolean categoryMatches, boolean titleMatches, boolean summaryMatches, Boolean pdfMatches,
                   Boolean attachmentMatches, Boolean attachmentLinkMatches) {
        boolean verified() {
            return categoryMatches && titleMatches && summaryMatches && !Boolean.FALSE.equals(attachmentMatches)
                    && !Boolean.FALSE.equals(attachmentLinkMatches);
        }
    }
    record Readback(@com.fasterxml.jackson.annotation.JsonUnwrapped Receipt receipt, Integer versionNo, String baseline,
                    String source, boolean sourceMatches, boolean fieldsMatch, boolean relationsMatch,
                    Boolean originalMatches, String attachmentName, String attachmentUrl,
                    String enabled, String publication, String validFlag, boolean collectorCreated,
                    List<Difference> differences, List<String> qualityIssues) {}
    record Plan(Operation operation, String doi, Candidate target, List<Candidate> candidates,
                List<Difference> differences, ObjectNode before, String baseline,
                Map<String, String> form, @com.fasterxml.jackson.annotation.JsonProperty("uploadPdf") boolean uploadOriginal,
                List<Candidate> related, boolean similarityChecked,
                boolean metadataCorrection, String replacementAttachmentId) {
        Plan {
            related = related == null ? List.of() : List.copyOf(related);
        }

        Plan(Operation operation, String doi, Candidate target, List<Candidate> candidates,
             List<Difference> differences, ObjectNode before, String baseline, Map<String,String> form, boolean uploadPdf) {
            this(operation, doi, target, candidates, differences, before, baseline, form, uploadPdf, List.of(), false);
        }

        Plan(Operation operation, String doi, Candidate target, List<Candidate> candidates,
             List<Difference> differences, ObjectNode before, String baseline, Map<String,String> form, boolean uploadPdf,
             List<Candidate> related, boolean similarityChecked) {
            this(operation, doi, target, candidates, differences, before, baseline, form, uploadPdf, related, similarityChecked, false);
        }

        Plan(Operation operation, String doi, Candidate target, List<Candidate> candidates,
             List<Difference> differences, ObjectNode before, String baseline, Map<String,String> form, boolean uploadPdf,
             List<Candidate> related, boolean similarityChecked, boolean metadataCorrection) {
            this(operation, doi, target, candidates, differences, before, baseline, form, uploadPdf, related,
                    similarityChecked, metadataCorrection, null);
        }

        boolean guideReclassification() {
            return operation == Operation.UPDATE && before != null && "8".equals(before.path("type").asText())
                    && "8-2".equals(before.path("childType").asText()) && "17".equals(form.get("type"));
        }
    }

    static final class ReviewChanged extends RuntimeException {
        ReviewChanged(String message) { super(message); }
    }

    private static final Pattern DOI = Pattern.compile("(?i)\\b10\\.[0-9]{4,9}/[-._;()/:a-z0-9]+");
    private static final Pattern HAN_PHRASE = Pattern.compile("\\p{IsHan}{8,}");
    private static final List<String> BUSINESS_FIELDS = List.of("id", "name", "type", "childType", "knowledgeClass",
            "version", "source", "remark", "modifyTime", "lockStatus", "validFlag", "isStart",
            "submitStatus", "auditStatus", "releaseStatus", "content", "doi");
    private static final String REFERENCES = "references";
    private static final String MANUAL_TARGET = "人工指定同类业务知识";
    private static final String ALIAS_TARGET = "同类说明书的项目名称等价";
    private static final List<List<String>> MANUAL_NAMES = List.of(
            List.of("天冬氨酸氨基转移酶", "谷草转氨酶", "谷草转氨基酶"),
            List.of("丙氨酸氨基转移酶", "谷丙转氨酶", "谷丙转氨基酶"),
            List.of("甲状腺B型超声", "甲状腺B超", "甲状腺超声"),
            List.of("变应原特异性", "过敏原特异性"),
            List.of("超声心动图", "心脏超声心动图"),
            List.of("促甲状腺激素", "促甲状腺素"));
    private final ObjectMapper json;
    private final CdssClient cdss;
    private final KnowledgeTemplates templates;
    private final KnowledgeWorkflow workflow;
    private final SyncOrigins origins;
    private final Store store;

    BusinessKnowledge(ObjectMapper json, CdssClient cdss, KnowledgeTemplates templates, KnowledgeWorkflow workflow,
                      SyncOrigins origins, Store store) {
        this.json = json;
        this.cdss = cdss;
        this.templates = templates;
        this.workflow = workflow;
        this.origins = origins;
        this.store = store;
    }

    Plan plan(Knowledge draft, Material material, String selectedId) {
        var schema = workflow.schema(draft);
        requireDestination(draft, schema.category());
        String doi = doiOf(draft, material);
        var candidates = candidates(draft, material, schema.category(), doi);
        var selected = candidates.stream().filter(item -> item.id().equals(selectedId)).findFirst().orElse(null);
        if (!trim(selectedId).isBlank() && selected == null) throw conflict("该业务记录已移出匹配范围，请重新查重");
        if (candidates.isEmpty()) {
            return new Plan(Operation.CREATE, doi, null, List.of(), List.of(), null, null, Map.of(), material.businessAttachment(),
                    related(draft, material, schema.category(), doi), true);
        }
        if (selected == null && candidates.size() > 1) {
            return new Plan(Operation.CHOOSE, doi, null, candidates, List.of(), null, null, Map.of(), false);
        }
        var target = selected == null ? candidates.getFirst() : selected;
        var before = snapshot(target.id(), schema.category());
        if (!inScope(before, draft, schema.category()) || (!target.basis().equals("已关联业务主键")
                && match(before, draft, material, doi) == null)) {
            throw conflict("4.23 记录已变化，请重新查重");
        }
        return compare(draft, material, schema, doi, target, candidates, before);
    }

    Plan reviewUnclassifiedReference(Knowledge draft, Material material, Candidate previous) {
        var schema = workflow.schema(draft);
        var before = snapshot(previous.id(), schema.category());
        if (!inScope(before, draft, schema.category())) throw conflict("原对照记录的业务类型或有效状态已变化");
        var target = candidate(before, previous.basis());
        var doi = doiOf(draft, material);
        var comparison = compare(draft, material, schema, doi, target, List.of(target), before);
        return new Plan(Operation.REFERENCE_ONLY, doi, target, List.of(target), comparison.differences(),
                before, comparison.baseline(), Map.of(), false);
    }

    Plan guidePlan(Knowledge draft, Material material) {
        var schema = workflow.schema(draft);
        requireDestination(draft, schema.category());
        String remote = draft.updateTargetId();
        origins.requireOwned(remote);
        var before = snapshot(remote, schema.category());
        if (!material.pdf() || !"17".equals(schema.category().code()) || !eligibleGuideOrigin(before)) {
            throw conflict("4.23 原检查知识的类别、关联或启用状态已变化，请重新核对");
        }
        if (workflow.relations(draft).getOrDefault("icd10Ids", List.of()).isEmpty()) {
            throw bad("指南修订需选择原文支持的 ICD-10 字典");
        }
        String doi = doiOf(draft, material);
        requireNoGuideMatch(draft, material, schema.category(), doi);
        var target = candidate(before, "已关联业务主键");
        var comparison = compare(draft, material, schema, doi, target, List.of(target), before, RevisionMode.RECLASSIFY_GUIDE);
        if (comparison.uploadOriginal()) throw conflict("4.23 未找到与采集端一致的 PDF 原件，请先核对附件");
        return comparison;
    }

    Plan contentPlan(Knowledge draft, Material material) {
        var schema = workflow.schema(draft);
        requireDestination(draft, schema.category());
        String remote = draft.updateTargetId();
        origins.requireOwned(remote);
        var before = snapshot(remote, schema.category());
        if (material.pdf() || !"8".equals(schema.category().type()) || !targetCategory(before, draft, schema.category())) {
            throw conflict("4.23 原检验检查知识的类别已变化，请重新核对");
        }
        var target = candidate(before, "已关联业务主键");
        return compare(draft, material, schema, doiOf(draft, material), target, List.of(target), before, RevisionMode.REPLACE_CONTENT);
    }

    Plan guideQualityPlan(Knowledge draft, Material material, Material previous) {
        var schema = workflow.schema(draft);
        requireDestination(draft, schema.category());
        String id = draft.updateTargetId();
        origins.requireOwned(id);
        var before = snapshot(id, schema.category());
        if (!material.pdf() || !"17".equals(draft.typeCode()) || !targetCategory(before,draft,schema.category())
                || !stoppedAndUnlocked(before) || before.path("attachments").size() != 1
                || matchingOriginalPath(before,previous) == null) {
            throw conflict("请核对已停用指南的当前类别与唯一原件，再办理修订");
        }
        var target = candidate(before,"已关联业务主键");
        return compare(draft,material,schema,doiOf(draft,material),target,List.of(target),before,RevisionMode.REVIEW_GUIDE);
    }

    static boolean stoppedAndUnlocked(JsonNode row) {
        return row.path("validFlag").asInt() == 1 && row.path("isStart").asInt(-1) == 0
                && row.path("releaseStatus").asInt(-1) >= 0 && row.path("releaseStatus").asInt() != 1
                && row.path("lockStatus").asInt(-1) == 0;
    }

    Plan metadataPlan(Knowledge draft) {
        var schema = workflow.schema(draft);
        String remote = draft.updateTargetId();
        origins.requireOwned(remote);
        var before = snapshot(remote, schema.category());
        if (!targetCategory(before, draft, schema.category()) || !metadataEditable(before)) {
            throw conflict("仅可清理采集系统首建、已分类、停用且未发布的业务知识出处和备注");
        }
        ObjectNode document = layout(before);
        if (document == null) throw conflict("业务正文格式无法识别，请在原文复核中处理");
        var content = document.withObjectProperty("content");
        String source = before.path("source").asText("");
        String remark = before.path("remark").asText("");
        JsonNode previousCitation = content.path(KnowledgeText.SOURCE);
        String citation = display(previousCitation);
        String revisedSource = KnowledgeText.authority(source) ? source : "";
        String revisedCitation = revisedSource.isBlank() ? "" : KnowledgeText.cleanCitation(citation);
        String revisedRemark = KnowledgeText.cleanRemark(remark);
        var changes = new ArrayList<Difference>();
        add(changes, "来源机构", source, revisedSource);
        add(changes, "资料出处", citation, revisedCitation);
        add(changes, "业务备注", remark, revisedRemark);
        if (changes.isEmpty()) throw conflict("业务出处及备注已符合清理规则");
        if (!citation.equals(revisedCitation)) {
            if (revisedCitation.isBlank()) content.remove(KnowledgeText.SOURCE);
            else if (previousCitation instanceof ObjectNode wrapped && wrapped.path("content").isTextual()) {
                wrapped.put("content", "<p>" + org.springframework.web.util.HtmlUtils.htmlEscape(revisedCitation) + "</p>");
            } else {
                content.put(KnowledgeText.SOURCE, "<p>" + org.springframework.web.util.HtmlUtils.htmlEscape(revisedCitation) + "</p>");
            }
        }
        var form = attachmentReferenceForm(before, schema.category(), document.toString());
        form.put("source", revisedSource);
        form.put("remark", revisedRemark);
        var target = candidate(before, "已关联业务主键");
        return new Plan(Operation.UPDATE, remoteDoi(before), target, List.of(target), List.copyOf(changes), before,
                fingerprint(before), Map.copyOf(form), false, List.of(), false, true);
    }

    static boolean metadataEditable(JsonNode row) {
        return row.path("validFlag").asInt() == 1 && row.path("isStart").asInt(-1) == 0
                && row.path("releaseStatus").asInt(-1) == 0 && row.path("lockStatus").asInt(-1) == 0;
    }

    boolean metadataNeedsCorrection(JsonNode row) {
        String source = row.path("source").asText("");
        String remark = row.path("remark").asText("");
        ObjectNode body = layout(row);
        if (body == null) return false;
        String citation = display(body.path("content").path(KnowledgeText.SOURCE));
        return !remark.equals(KnowledgeText.cleanRemark(remark))
                || (!source.isBlank() && !KnowledgeText.authority(source)) || !citation.equals(KnowledgeText.cleanCitation(citation));
    }

    boolean eligibleGuideOrigin(JsonNode item) {
        return "8".equals(item.path("type").asText()) && "8-2".equals(item.path("childType").asText())
                && "08".equals(item.path("knowledgeClass").asText()) && item.path("validFlag").asInt() == 1
                && "0".equals(item.path("isStart").asText()) && "0".equals(item.path("releaseStatus").asText())
                && "0".equals(item.path("lockStatus").asText())
                && relation(item.path("itemIds")).isEmpty();
    }

    void verifyGuideReclassification(Knowledge draft, Material material, Plan approved) {
        var category = workflow.schema(draft).category();
        if (!findMatches(draft, material, category, approved.doi()).isEmpty()) {
            throw new ReviewChanged("目标指南类别出现同 DOI 或同名知识，请重新查重");
        }
        if (!new java.util.HashSet<>(related(draft, material, category, approved.doi())).equals(new java.util.HashSet<>(approved.related()))) {
            throw new ReviewChanged("目标指南类别的相似资料发生变化，请重新查重");
        }
    }

    void verifyContentRevision(Knowledge draft, Material material, Plan approved) {
        var category = workflow.schema(draft).category();
        if (!new java.util.HashSet<>(revisionRelated(draft, material, category, approved.doi()))
                .equals(new java.util.HashSet<>(approved.related()))) {
            throw new ReviewChanged("4.23 的复核对照资料发生变化，请重新查重");
        }
    }

    private void requireNoGuideMatch(Knowledge draft, Material material, KnowledgeTemplates.Category category, String doi) {
        if (!findMatches(draft, material, category, doi).isEmpty()) {
            throw conflict("目标指南类别已有同 DOI 或同名知识，请核对现有业务资料");
        }
    }

    void verifyCreate(Knowledge draft, Material material, Plan approved) {
        var category = workflow.schema(draft).category();
        String doi = doiOf(draft, material);
        if (!candidates(draft, material, category, doi).isEmpty()) {
            throw new ReviewChanged("4.23 出现了匹配知识，请重新查重并审核处理方式");
        }
        var current = related(draft, material, category, doi).stream().collect(java.util.stream.Collectors.toSet());
        if (!current.equals(new java.util.HashSet<>(approved.related()))) {
            throw new ReviewChanged("4.23 的相似资料发生变化，请重新核对并选择是否同步");
        }
    }

    boolean hasCreateMatch(Knowledge draft, Material material) {
        var category = workflow.schema(draft).category();
        return !candidates(draft, material, category, doiOf(draft, material)).isEmpty();
    }

    void requirePublishableForm(Map<String, String> form, Material material) {
        var issues = publishableIssues(form, material);
        if (!issues.isEmpty()) throw bad(issues.getFirst());
    }

    List<String> publishableIssues(Map<String, String> form, Material material) {
        var issues = new ArrayList<String>();
        String source = trim(form.get("source"));
        if (!source.isEmpty() && !KnowledgeText.authority(source)) {
            issues.add("填写的业务来源机构须为已核验的权威机构");
        }
        var body = parseLayout(form.get("content"));
        boolean containsProcessOrCompany = KnowledgeText.commercial(form.get("name")) || KnowledgeText.collectorNote(form.get("name"))
                || (body != null && body.path("content").valueStream().map(this::display)
                        .anyMatch(s -> KnowledgeText.commercial(s) || KnowledgeText.collectorNote(s)));
        if (containsProcessOrCompany) issues.add("业务知识的标题、正文和出处请使用通用表述，移除公司名与采集过程文字");
        if (KnowledgeText.hasWebAddress(form.get("name"))) issues.add("请将标题中的来源网址移到「出处补充」");
        if (material.pdf() && (KnowledgeText.commercial(KnowledgeText.sourceLabel(material))
                || KnowledgeText.commercial(material.title()) || KnowledgeText.commercial(store.displayFileName(material)))) {
            issues.add("请使用权威机构发布、与当前稿件相符的 PDF 原件");
        }
        return List.copyOf(issues);
    }

    private List<Candidate> related(Knowledge draft, Material material, KnowledgeTemplates.Category category, String doi) {
        var terms = new LinkedHashSet<String>();
        addRelatedTerms(terms, draft.title());
        if (isLiterature(category.type())) addRelatedTerms(terms, material.title());
        var related = new LinkedHashMap<String, Candidate>();
        var filters = scope(category, draft);
        for (String term : terms) {
            filters.put("name", term);
            for (var row : cdss.search(filters, 1, 50).rows()) {
                String id = row.path("id").asText();
                String title = row.path("name").asText();
                if (id.isBlank() || !inScope(row, draft, category) || match(row, draft, material, doi) != null) continue;
                if (!similarTitle(draft.title(), title) && !(isLiterature(category.type()) && similarTitle(material.title(), title))) continue;
                related.putIfAbsent(id, candidate(row, "同类标题相近"));
            }
        }
        if (isLiterature(category.type())) relatedLiteratureClasses(draft,material,category,doi,related);
        return related.values().stream().sorted(Comparator.comparing((Candidate item) -> !item.basis().startsWith("其他子类"))
                .thenComparing(Candidate::title).thenComparing(Candidate::id)).limit(12).toList();
    }

    private void relatedLiteratureClasses(Knowledge draft, Material material, KnowledgeTemplates.Category category,
                                         String doi, Map<String,Candidate> related) {
        // Use focused business filters across classes. Cross-class matches are kept in the review references.
        var filters = scope(category,draft);
        filters.remove("knowledgeClass");
        var terms = new LinkedHashSet<>(List.of(titleQuery(draft.title()),titleQuery(material.title())));
        terms.remove("");
        var rows = new LinkedHashMap<String,JsonNode>();
        for (String term : terms) {
            filters.put("name",term);
            cdss.search(filters,1,50).rows().forEach(row -> rows.putIfAbsent(row.path("id").asText(),row));
        }
        if (!doi.isBlank()) {
            filters.remove("name");
            filters.put("source",doi);
            cdss.search(filters,1,50).rows().forEach(row -> rows.putIfAbsent(row.path("id").asText(),row));
        }
        rows.forEach((id,row) -> {
            if (id.isBlank() || !sameKind(row,category) || inScope(row,draft,category)) return;
            String basis = match(row,draft,material,doi);
            if (basis != null) related.putIfAbsent(id,candidate(row,"其他子类 · " + basis));
            else if (similarTitle(draft.title(),row.path("name").asText()) || similarTitle(material.title(),row.path("name").asText())) {
                related.putIfAbsent(id,candidate(row,"其他子类 · 标题相近"));
            }
        });
    }

    private List<Candidate> revisionRelated(Knowledge draft, Material material, KnowledgeTemplates.Category category, String doi) {
        var alternatives = new LinkedHashMap<String,Candidate>();
        findMatches(draft, material, category, doi).forEach(item -> alternatives.put(item.id(), item));
        related(draft, material, category, doi).forEach(item -> alternatives.putIfAbsent(item.id(), item));
        alternatives.remove(draft.updateTargetId());
        return List.copyOf(alternatives.values());
    }

    private void addRelatedTerms(LinkedHashSet<String> terms, String title) {
        String segment = titleQuery(title);
        boolean han = segment.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
        int width = han ? 4 : 7;
        if (segment.length() < width) return;
        terms.add(segment.substring(0, width));
        if (segment.length() >= 2 * width) {
            int center = (segment.length() - width) / 2;
            terms.add(segment.substring(center, center + width));
        }
    }

    private boolean similarTitle(String left, String right) {
        String a = titleKey(left), b = titleKey(right);
        int shortest = Math.min(a.length(), b.length()), longest = Math.max(a.length(), b.length());
        if (shortest < 6) return false;
        if (a.contains(b) || b.contains(a)) return true;
        int commonPrefix = 0;
        while (commonPrefix < shortest && a.charAt(commonPrefix) == b.charAt(commonPrefix)) commonPrefix++;
        if (commonPrefix >= 6 && !a.isEmpty()
                && Character.UnicodeScript.of(a.codePointAt(0)) == Character.UnicodeScript.HAN) return true;
        var phrases = HAN_PHRASE.matcher(a);
        while (phrases.find()) {
            String phrase = phrases.group();
            for (int start = 0; start + 8 <= phrase.length(); start++) {
                if (b.contains(phrase.substring(start, start + 8))) return true;
            }
        }
        if (shortest * 10 < longest * 6) return false;
        var pairs = new java.util.HashSet<String>();
        for (int i = 1; i < a.length(); i++) pairs.add(a.substring(i - 1, i + 1));
        var other = new java.util.HashSet<String>();
        for (int i = 1; i < b.length(); i++) other.add(b.substring(i - 1, i + 1));
        int total = pairs.size() + other.size();
        pairs.retainAll(other);
        return pairs.size() >= 4 && pairs.size() * 3 >= total;
    }

    Reference reference(Knowledge draft, String remoteId) {
        var schema = workflow.schema(draft);
        var category = schema.category();
        var item = cdss.knowledge(BusinessLiterature.key(remoteId));
        var attachments = new ArrayList<ReferenceFile>();
        for (JsonNode file : cdss.attachments(remoteId)) {
            if (file.path("validFlag").asInt(1) != 1) continue;
            String path = DocumentReader.withDefault(file.path("knowledgeAffix").asText(""), file.path("url").asText(""));
            if (path.isBlank()) continue;
            String name = DocumentReader.withDefault(file.path("affixName").asText(""), file.path("name").asText(""));
            try { attachments.add(new ReferenceFile(DocumentReader.withDefault(name, "业务原件"), cdss.attachmentUrl(path))); }
            catch (org.springframework.web.server.ResponseStatusException unusablePath) {
                attachments.add(new ReferenceFile(DocumentReader.withDefault(name, "业务原件"), null));
            }
        }
        String summary = "";
        var layout = layout(item);
        if (layout != null) {
            var fields = layout.path("content");
            summary = valueText(fields.path(schema.summaryKey()));
            if (summary.isBlank()) summary = valueText(fields.path("abstract"));
            if (summary.isBlank()) summary = valueText(fields.path("summary"));
        }
        if (summary.isBlank() && item.path("content").isTextual() && layout == null) summary = item.path("content").asText();
        String name = DocumentReader.withDefault(item.path("knowledgeClassName").asText(""), item.path("knowledgeClass").asText(""));
        String entry = switch (item.path("type").asText(category.type())) {
            case "17" -> "临床指南知识 · 类型选「指南」";
            case "30" -> "临床指南知识 · 类型选「书籍」";
            case "31" -> "临床指南知识 · 类型选「期刊」";
            case "8" -> "检验检查说明书 · " + ("8-2".equals(item.path("childType").asText()) ? "检查知识" : "检验知识");
            default -> category.name();
        };
        return new Reference(candidate(item, ""), entry, name, item.path("source").asText(""),
                limit(Jsoup.parse(summary).text(), 700), item.path("isStart").asText(null), item.path("releaseStatus").asText(null),
                item.path("version").asText(""), item.path("modifyTime").asText(""), cdss.managementUrl(), List.copyOf(attachments));
    }

    Page<Candidate> targets(Knowledge draft, String query, int page) {
        if (trim(query).isBlank() || page < 1) throw bad("请输入业务知识名称并选择有效页码");
        var category = workflow.schema(draft).category();
        var filters = scope(category,draft);
        filters.put("name",query.strip());
        var result = cdss.search(filters,page,15);
        var rows = new ArrayList<Candidate>();
        for (var item : result.rows()) {
            if (inScope(item,draft,category)) rows.add(candidate(item,MANUAL_TARGET));
        }
        return new Page<>(rows,result.total(),page,15);
    }

    Plan manualPlan(Knowledge draft, Material material, String targetId) {
        String id = BusinessLiterature.key(targetId);
        var schema = workflow.schema(draft);
        requireDestination(draft, schema.category());
        if (draft.updateTargetId() != null && !id.equals(draft.updateTargetId())) throw conflict("修订稿须沿用已关联的业务主键");
        if ("4.23 知识管理".equals(material.sourceName()) && trim(material.externalRef()).startsWith("CDSS:" + schema.category().type() + ":")
                && !material.externalRef().startsWith("CDSS:" + schema.category().type() + ":" + id + ":")) {
            throw conflict("从同类业务记录取得的文献须沿用其原业务主键");
        }
        var before = snapshot(id,schema.category());
        if (!inScope(before,draft,schema.category())) throw conflict("所选知识与稿件的业务类型或子类不符");
        String doi = doiOf(draft, material);
        String nativeDoi = remoteDoi(before);
        if (isLiterature(schema.category().type()) && !doi.isBlank() && !nativeDoi.isBlank() && !doi.equals(nativeDoi)) {
            throw conflict("两篇文献的 DOI 不同，请核对业务目标");
        }
        var target = candidate(before,MANUAL_TARGET);
        return compare(draft,material,schema,doi,target,List.of(target),before);
    }

    private List<Candidate> candidates(Knowledge draft, Material material, KnowledgeTemplates.Category category, String doi) {
        if (draft.updateTargetId() != null) {
            var item = cdss.knowledge(draft.updateTargetId());
            if (!inScope(item, draft, category)) throw conflict("关联知识的类型或类别已变化，请核对业务记录");
            return List.of(candidate(item, "已关联业务主键"));
        }
        if ("4.23 知识管理".equals(material.sourceName()) && trim(material.externalRef()).startsWith("CDSS:")) {
            String[] source=material.externalRef().split(" ",2)[0].split(":",-1);
            if(source.length==4 && source[1].equals(category.type())) {
                var original=cdss.knowledge(BusinessLiterature.key(source[2]));
                if(inScope(original,draft,category)) return List.of(candidate(original,"已关联业务主键"));
                throw conflict("这份业务文献的分类已变更，请核对来源后再审核");
            }
        }
        return findMatches(draft, material, category, doi);
    }

    private List<Candidate> findMatches(Knowledge draft, Material material, KnowledgeTemplates.Category category, String doi) {
        var scope = scope(category, draft);
        var matches = new LinkedHashMap<String, Candidate>();
        if (!doi.isBlank() && isLiterature(category.type())) {
            search(scope, draft, material, category, doi, matches);
        } else {
            var terms = new LinkedHashSet<String>();
            terms.add(titleQuery(draft.title()));
            if ("8".equals(category.type())) {
                String title = manualStem(draft.title());
                if (titleKey(title).length() >= 2) terms.add(titleQuery(title));
                for (var names : MANUAL_NAMES) {
                    String found = equivalentPart(title, names);
                    if (found != null) names.forEach(name -> terms.add(titleQuery(title.replace(found, name))));
                }
            }
            if (isLiterature(category.type())) terms.add(titleQuery(material.title()));
            terms.remove("");
            for (String title : terms) {
                var filters = new LinkedHashMap<>(scope);
                filters.put("name", title);
                search(filters, draft, material, category, doi, matches);
            }
        }
        var byDoi = matches.values().stream().filter(row -> row.basis().equals("DOI 一致")).toList();
        return byDoi.isEmpty() ? List.copyOf(matches.values()) : byDoi;
    }

    private void search(Map<String, String> filters, Knowledge draft, Material material, KnowledgeTemplates.Category category,
                        String doi, Map<String, Candidate> matches) {
        int pageSize = 50;
        // The business query has no DOI predicate. Read the selected type/class and match DOI in its source fields.
        for (int page = 1; page <= 30; page++) {
            var result = cdss.search(filters, page, pageSize);
            for (JsonNode row : result.rows()) {
                if (!inScope(row, draft, category)) continue;
                String basis = match(row, draft, material, doi);
                if (basis != null && !row.path("id").asText().isBlank()) {
                    var item = candidate(row, basis);
                    matches.putIfAbsent(item.id(), item);
                }
            }
            if (result.rows().isEmpty() || (result.total() >= 0 ? (long) page * pageSize >= result.total()
                    : result.rows().size() < pageSize)) return;
        }
        throw conflict("4.23 候选范围过大，无法完成查重。请缩小知识子类后再审核");
    }

    private boolean inScope(JsonNode item, Knowledge draft, KnowledgeTemplates.Category category) {
        return sameKind(item,category)
                && (trim(draft.knowledgeClass()).isBlank() || draft.knowledgeClass().equals(item.path("knowledgeClass").asText(""))
                    || (legacyManualScope(category, draft) && item.path("knowledgeClass").asText("").isBlank()));
    }

    private boolean sameKind(JsonNode item, KnowledgeTemplates.Category category) {
        return category.type().equals(item.path("type").asText()) && item.path("validFlag").asInt(1) == 1
                && trim(category.childType()).equals(item.path("childType").asText(""));
    }

    private boolean legacyManualScope(KnowledgeTemplates.Category category, Knowledge draft) {
        return "8".equals(category.type()) && "08".equals(draft.knowledgeClass());
    }

    private Map<String,String> scope(KnowledgeTemplates.Category category, Knowledge draft) {
        var filters = new LinkedHashMap<String,String>();
        filters.put("type", category.type());
        if (List.of("17","30","31").contains(category.type())) filters.put("guideType", category.type());
        if (category.childType() != null) filters.put("childType", category.childType());
        if (!trim(draft.knowledgeClass()).isBlank() && !legacyManualScope(category, draft)) filters.put("knowledgeClass", draft.knowledgeClass());
        return filters;
    }

    private String match(JsonNode row, Knowledge draft, Material material, String doi) {
        if ("8".equals(row.path("type").asText())) {
            String name = row.path("name").asText("");
            if (name.isBlank()) return null;
            if (name.equals(draft.title())) return "类别及知识标题一致";
            return manualKey(name).equals(manualKey(draft.title())) ? ALIAS_TARGET : null;
        }
        String existing = titleKey(row.path("name").asText());
        if (!isLiterature(row.path("type").asText())) {
            return !existing.isBlank() && existing.equals(titleKey(draft.title())) ? "类别及知识标题一致" : null;
        }
        String remoteDoi = remoteDoi(row);
        if (!doi.isBlank() && !remoteDoi.isBlank()) return doi.equals(remoteDoi) ? "DOI 一致" : null;
        if (!existing.isBlank() && (existing.equals(titleKey(draft.title())) || existing.equals(titleKey(material.title())))) {
            return "类别及标题一致";
        }
        return null;
    }

    private boolean isLiterature(String type) { return List.of("17","30","31").contains(type); }

    private Candidate candidate(JsonNode row, String basis) {
        String id = row.path("id").asText();
        return new Candidate(id, row.path("name").asText(), row.path("knowledgeClass").asText(""),
                remoteDoi(row), basis, cdss.previewUrl(id), origins.owns(id));
    }

    private Plan compare(Knowledge draft, Material material, KnowledgeTemplates.Schema schema, String doi,
                         Candidate target, List<Candidate> candidates, ObjectNode original) {
        return compare(draft, material, schema, doi, target, candidates, original, RevisionMode.STANDARD);
    }

    private Plan compare(Knowledge draft, Material material, KnowledgeTemplates.Schema schema, String doi,
                         Candidate target, List<Candidate> candidates, ObjectNode original, RevisionMode mode) {
        boolean guideChange = mode == RevisionMode.RECLASSIFY_GUIDE;
        boolean guideReview = mode == RevisionMode.REVIEW_GUIDE;
        boolean replaceContent = mode == RevisionMode.REPLACE_CONTENT || guideChange;
        var draftFields = workflow.fields(draft);
        ObjectNode incoming = templates.cdssContent(schema, material, draft.summary(), draftFields);
        ObjectNode oldLayout = layout(original);
        ObjectNode merged = oldLayout == null || replaceContent ? incoming.deepCopy() : oldLayout.deepCopy();
        var changes = new ArrayList<Difference>();
        if (guideChange) {
            changes.add(new Difference("业务类别", "检验检查说明书 › 检查知识 / 08", "临床指南知识 / " + draft.knowledgeClass()));
        }
        String sourceLabel = KnowledgeText.businessSource(material, draftFields.get(KnowledgeText.SOURCE));
        add(changes, "来源机构", original.path("source").asText(""), sourceLabel);
        String remark = original.path("remark").asText("");
        String savedRemark = KnowledgeText.cleanRemark(remark);
        if (target.collectorCreated()) add(changes, "业务备注", remark, savedRemark);
        String savedTitle = MANUAL_TARGET.equals(target.basis()) || ALIAS_TARGET.equals(target.basis())
                ? original.path("name").asText() : draft.title();
        add(changes, "标题", original.path("name").asText(), savedTitle);
        if (oldLayout == null && !original.path("content").asText("").isBlank()) {
            add(changes, "原有正文", display(original.path("content")), "按已审核稿件转换为模板正文");
        }
        var values = merged.withObjectProperty("content");
        JsonNode oldValues = oldLayout == null ? json.createObjectNode() : oldLayout.path("content");
        if (guideChange && oldValues.hasNonNull(REFERENCES)) {
            values.set(REFERENCES, oldValues.get(REFERENCES).deepCopy());
            ensureField(merged, oldLayout, REFERENCES);
        }
        if (material.pdf() || replaceContent) {
            var retained = new LinkedHashSet<String>();
            incoming.path("content").fieldNames().forEachRemaining(retained::add);
            if (material.pdf()) retained.add(REFERENCES);
            var removed = new ArrayList<String>();
            oldValues.fieldNames().forEachRemaining(key -> {
                if (!retained.contains(key)) removed.add(key);
            });
            for (String key : removed) {
                JsonNode old = oldValues.path(key);
                values.remove(key);
                String label = schema.fields().stream().filter(field -> field.id().equals(key))
                        .map(KnowledgeTemplates.Field::label).findFirst().orElse(key);
                changes.add(new Difference(label, differenceText(old), ""));
            }
        }
        incoming.path("content").fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode old = oldValues.path(key);
            JsonNode next = entry.getValue();
            if (REFERENCES.equals(key) && !valueText(old).isBlank()) {
                next = json.getNodeFactory().textNode(mergeReferences(valueText(old),valueText(next)));
            }
            if (sameValue(key, old, next)) return;
            if (old instanceof ObjectNode wrapped && wrapped.path("content").isTextual()) {
                values.set(key, wrapped.deepCopy().set("content", next));
            } else {
                values.set(key, next);
            }
            ensureField(merged, incoming, key);
            String label = schema.fields().stream().filter(field -> field.id().equals(key)).map(KnowledgeTemplates.Field::label)
                    .findFirst().orElse("abstract".equals(key) ? "摘要" : key);
            changes.add(new Difference(label, differenceText(old), differenceText(next)));
        });
        var relationChanges = new LinkedHashMap<String, List<String>>();
        workflow.relations(draft).forEach((key, value) -> {
            var existing = relation(original.path(key));
            if (!existing.equals(value.stream().distinct().sorted().toList())) {
                relationChanges.put(key, value);
                add(changes, relationLabel(key), String.join("、", existing), String.join("、", value));
            }
        });
        String originalPath = material.businessAttachment() ? matchingOriginalPath(original, material) : null;
        boolean attach = material.businessAttachment() && originalPath == null;
        if (attach) {
            String oldFile = guideReview ? original.path("attachments").path(0).path("name").asText() : "现有附件保留";
            String label = material.pdf() ? "PDF 原件" : material.word() ? "Word 原件" : "图片原件";
            changes.add(new Difference(label, oldFile, store.displayFileName(material) + " · SHA-256 " + material.sha256()));
        }
        String content = merged.toString();
        if (originalPath != null) {
            var proposed = original.deepCopy();
            proposed.put("content", content);
            String fileName = attachmentName(original, originalPath);
            String withNamedOriginal = readableAttachmentContent(proposed, originalPath, fileName);
            if (withNamedOriginal != null) {
                content = withNamedOriginal;
                changes.add(new Difference(material.pdf() ? "PDF 显示名称" : "原件链接", differenceText(oldValues.path(REFERENCES)), fileName));
            }
        }
        boolean missingClass = original.path("knowledgeClass").asText("").isBlank();
        if (missingClass) changes.add(new Difference("业务类别", "4.23 未分类", "仅供对照"));
        if (missingClass || (!changes.isEmpty() && !target.collectorCreated())) {
            return new Plan(Operation.REFERENCE_ONLY, doi, target, candidates, List.copyOf(changes),
                    original, fingerprint(original), Map.of(), false);
        }
        var form = new LinkedHashMap<String, String>();
        form.put("name", savedTitle);
        form.put("type", schema.category().type());
        form.put("content", content);
        form.put("source", sourceLabel);
        form.put("remark", savedRemark);
        putRelations(form, relationChanges);
        if (guideChange) {
            form.put("knowledgeClass", draft.knowledgeClass());
            form.put("childType", "");
            return new Plan(Operation.UPDATE, doi, target, candidates, List.copyOf(changes), original, fingerprint(original),
                    Map.copyOf(form), attach, related(draft, material, schema.category(), doi), true);
        }
        if (guideReview) {
            String replacement = attach ? requireText(original.path("attachments").path(0).path("id").asText(), "原 PDF 附件主键缺失") : null;
            return new Plan(changes.isEmpty() ? Operation.SKIP : Operation.UPDATE, doi, target, candidates, List.copyOf(changes),
                    original, fingerprint(original), Map.copyOf(form), attach, revisionRelated(draft, material, schema.category(), doi),
                    true,false,replacement);
        }
        if (replaceContent) {
            return new Plan(changes.isEmpty() ? Operation.SKIP : Operation.UPDATE, doi, target, candidates, List.copyOf(changes),
                    original, fingerprint(original), Map.copyOf(form), attach, revisionRelated(draft, material, schema.category(), doi), true);
        }
        return new Plan(changes.isEmpty() ? Operation.SKIP : Operation.UPDATE, doi, target, candidates,
                List.copyOf(changes), original, fingerprint(original), Map.copyOf(form), attach);
    }

    ObjectNode snapshot(String remoteId, KnowledgeTemplates.Category category) {
        JsonNode item = cdss.knowledge(remoteId);
        ObjectNode state = json.createObjectNode();
        BUSINESS_FIELDS.forEach(key -> { if (item.hasNonNull(key)) state.set(key, item.get(key)); });
        category.relations().forEach(key -> state.set(key, json.valueToTree(relation(item.path(key)))));
        if ("17".equals(category.code()) && "8-2".equals(item.path("childType").asText())) {
            state.set("itemIds", json.valueToTree(relation(item.path("itemIds"))));
        }
        List<ObjectNode> attachments = new ArrayList<>();
        for (JsonNode row : cdss.attachments(remoteId)) {
            if (row.path("validFlag").asInt(1) != 1) continue;
            var attachment = json.createObjectNode();
            attachment.put("id", row.path("id").asText(""));
            attachment.put("path", DocumentReader.withDefault(row.path("knowledgeAffix").asText(""), row.path("url").asText("")));
            attachment.put("name", DocumentReader.withDefault(row.path("affixName").asText(""), row.path("name").asText("")));
            attachment.put("type", row.path("type").asText(""));
            attachments.add(attachment);
        }
        attachments.sort(Comparator.comparing(itemNode -> itemNode.path("path").asText() + "\n" + itemNode.path("id").asText()));
        state.putArray("attachments").addAll(attachments);
        return state;
    }

    void requireDestination(Knowledge draft, KnowledgeTemplates.Category category) {
        if (!templates.liveDestination(category, draft.knowledgeClass()))
            throw conflict("4.23 未开放该知识入口或有效类别，请先核对类型与类别字典");
    }

    boolean targetCategory(JsonNode item, Knowledge draft, KnowledgeTemplates.Category category) {
        return !trim(draft.knowledgeClass()).isBlank() && trim(draft.knowledgeClass()).equals(item.path("knowledgeClass").asText(""))
                && inScope(item, draft, category);
    }

    boolean matchesUpdate(Plan plan, ObjectNode current, boolean ignoreReferences) {
        if (!plan.form().get("name").equals(current.path("name").asText())
                || !KnowledgeText.cleanRemark(plan.form().get("remark")).equals(current.path("remark").asText(""))) return false;
        if (!plan.form().getOrDefault("source", current.path("source").asText("")).equals(current.path("source").asText(""))) return false;
        if (plan.metadataCorrection()) {
            return sameMetadataUpdate(plan, current);
        }
        for (String key : List.of("type", "childType", "knowledgeClass", "version", "validFlag", "lockStatus")) {
            String expected = plan.before().path(key).asText("");
            if (plan.guideReclassification()) expected = plan.form().getOrDefault(key, expected);
            if (!expected.equals(current.path(key).asText(""))) return false;
        }
        // The business save route can stop a previously enabled record when its review or release is reset.
        if (plan.before().path("isStart").asInt(0) == 0 && current.path("isStart").asInt(0) != 0) return false;
        ObjectNode desired = parseLayout(plan.form().get("content"));
        ObjectNode actual = layout(current);
        if (actual == null || desired == null) return false;
        var keys = new LinkedHashSet<String>();
        desired.path("content").fieldNames().forEachRemaining(keys::add);
        actual.path("content").fieldNames().forEachRemaining(keys::add);
        if (ignoreReferences) keys.remove(REFERENCES);
        for (String key : keys) {
            if (!sameValue(key, desired.path("content").path(key), actual.path("content").path(key))) return false;
        }
        for (var property : plan.before().properties()) {
            if (!property.getValue().isArray() || property.getKey().equals("attachments")) continue;
            String key = property.getKey();
            if (!reviewedRelation(plan, key).equals(relation(current.path(key)))) return false;
        }
        var currentFiles = current.path("attachments").valueStream().map(file -> file.path("path").asText()).toList();
        String replacement = plan.replacementAttachmentId();
        if (replacement != null && (currentFiles.size() != 1
                || !replacement.equals(current.path("attachments").path(0).path("id").asText()))) return false;
        for (var old : plan.before().path("attachments")) {
            // The replacement keeps the reviewed attachment ID and verifies its new PDF bytes separately.
            if (replacement != null && replacement.equals(old.path("id").asText())) continue;
            if (!"1".equals(old.path("type").asText()) && !currentFiles.contains(old.path("path").asText())) return false;
        }
        return true;
    }

    private boolean sameMetadataUpdate(Plan plan, ObjectNode current) {
        List<String> changedFields = List.of("content", "source", "remark", "modifyTime");
        for (var field : plan.before().properties()) {
            if (!changedFields.contains(field.getKey()) && !field.getValue().equals(current.path(field.getKey()))) return false;
        }
        ObjectNode desired = parseLayout(plan.form().get("content"));
        ObjectNode actual = layout(current);
        if (desired == null || actual == null) return false;
        var expectedCitation = desired.withObjectProperty("content").remove(KnowledgeText.SOURCE);
        var actualCitation = actual.withObjectProperty("content").remove(KnowledgeText.SOURCE);
        return desired.equals(actual) && sameValue(KnowledgeText.SOURCE, expectedCitation == null
                ? json.missingNode() : expectedCitation, actualCitation == null ? json.missingNode() : actualCitation);
    }

    private List<String> reviewedRelation(Plan plan, String key) {
        if (plan.form().containsKey(key)) return List.of(plan.form().get(key));
        var supplied = plan.form().entrySet().stream().filter(e -> e.getKey().startsWith(key + "["))
                .map(Map.Entry::getValue).distinct().sorted().toList();
        return supplied.isEmpty() ? relation(plan.before().path(key)) : supplied;
    }

    // The native save operation rebuilds type-specific dictionary links even when the caller only changes content.
    Map<String,String> updateForm(Plan plan, KnowledgeTemplates.Category category, String content) {
        var payload = new LinkedHashMap<>(plan.form());
        payload.put("remark", KnowledgeText.cleanRemark(payload.get("remark")));
        if (category.childType() != null) payload.put("childType", category.childType());
        String classCode = payload.getOrDefault("knowledgeClass", plan.before().path("knowledgeClass").asText(""));
        if (!classCode.isBlank()) payload.put("knowledgeClass", classCode);
        for (String key : category.relations()) {
            putRelations(payload, Map.of(key, reviewedRelation(plan,key)));
        }
        payload.put("content", content);
        return payload;
    }

    String matchingOriginalPath(ObjectNode snapshot, Material material) {
        boolean unreadable = false;
        String extension = "." + material.formatCode().toLowerCase(Locale.ROOT);
        for (var file : snapshot.path("attachments")) {
            String path = file.path("path").asText();
            if (!hasExtension(path, file.path("name").asText(), extension)) continue;
            String checksum = cdss.attachmentChecksum(path, material.pdf());
            if (material.sha256().equals(checksum)) return path;
            if (checksum == null) unreadable = true;
        }
        if (unreadable) throw new CdssClient.RemoteFailure("4.23 有 " + material.formatCode() + " 附件无法核对原件校验值，请恢复文件读取后重试");
        return null;
    }

    Receipt receipt(Knowledge draft, Material material, ObjectNode actual, Plan plan) {
        String path = material.businessAttachment() ? matchingOriginalPath(actual, material) : null;
        return receipt(draft, material, actual, plan, path, material.businessAttachment());
    }

    private Receipt receipt(Knowledge draft, Material material, ObjectNode actual, Plan plan, String path, boolean checkAttachment) {
        var schema = workflow.schema(draft);
        var desired = templates.cdssContent(schema,material,draft.summary(),workflow.fields(draft)).path("content");
        String key = templates.summaryKey(schema, material);
        var body = layout(actual);
        String remote = actual.path("id").asText();
        String expectedClass = plan != null && plan.before() != null
                ? plan.form().getOrDefault("knowledgeClass", plan.before().path("knowledgeClass").asText("")) : trim(draft.knowledgeClass());
        return new Receipt(remote, cdss.previewUrl(remote), actual.path("type").asText(), actual.path("childType").asText(""),
                actual.path("knowledgeClass").asText(""), targetCategory(actual,draft,schema.category()) && expectedClass.equals(actual.path("knowledgeClass").asText(""))
                        && templates.liveDestination(schema.category(),draft.knowledgeClass()),
                (plan != null ? plan.form().getOrDefault("name",draft.title()) : draft.title()).equals(actual.path("name").asText()), body != null && desired.hasNonNull(key)
                        && sameValue(key, desired.path(key), body.path("content").path(key)),
                checkAttachment && material.pdf() ? path != null : null,
                checkAttachment ? path != null : null, checkAttachment ? originalLink(actual, path) : null);
    }

    Readback readback(Knowledge draft, Material material, ObjectNode actual, Plan plan, SyncReviews.SavedVersion version,
                      Boolean originalMatches) {
        JsonNode baseline = version != null ? savedSnapshot(version) : plan != null && plan.operation() == Operation.SKIP ? plan.before() : null;
        var schema = workflow.schema(draft);
        var expectedContent = baseline == null
                ? templates.cdssContent(schema, material, draft.summary(), workflow.fields(draft))
                : layout(baseline);
        JsonNode expected = expectedContent == null ? json.getNodeFactory().missingNode() : expectedContent.path("content");
        var actualLayout = layout(actual);
        JsonNode current = actualLayout == null ? json.getNodeFactory().missingNode() : actualLayout.path("content");
        String source = actual.path("source").asText("");
        String expectedSource = baseline == null ? KnowledgeText.businessSource(material, workflow.fields(draft).get(KnowledgeText.SOURCE))
                : baseline.path("source").asText("");
        var differences = new ArrayList<Difference>();
        add(differences, "来源机构", source, expectedSource);
        int beforeFields = differences.size();
        if (baseline != null) add(differences, "业务备注", actual.path("remark").asText(""), baseline.path("remark").asText(""));
        if (actualLayout == null && !actual.path("content").asText("").isBlank()) {
            differences.add(new Difference("业务正文格式", "旧版正文", "业务模板"));
        }

        var keys = new LinkedHashSet<String>();
        expected.fieldNames().forEachRemaining(keys::add);
        if (baseline != null) current.fieldNames().forEachRemaining(keys::add);
        for (String key : keys) {
            if (sameValue(key, current.path(key), expected.path(key))) continue;
            differences.add(new Difference(fieldLabel(schema, key), differenceText(current.path(key)), differenceText(expected.path(key))));
        }
        boolean fieldsMatch = differences.size() == beforeFields;
        int beforeRelations = differences.size();
        var draftRelations = workflow.relations(draft);
        for (String key : schema.category().relations()) {
            var expectedIds = baseline == null
                    ? draftRelations.getOrDefault(key, List.of()).stream().distinct().sorted().toList()
                    : relation(baseline.path(key));
            add(differences, relationLabel(key), String.join("、", relation(actual.path(key))), String.join("、", expectedIds));
        }

        var issues = new ArrayList<>(qualityIssues(draft, material, schema, current, source, actual));
        String attachment = null;
        if (material.businessAttachment()) {
            try { attachment = matchingOriginalPath(actual, material); }
            catch (CdssClient.RemoteFailure e) { issues.add(e.getMessage()); }
        }
        return new Readback(receipt(draft, material, actual, plan, attachment, material.businessAttachment()), version == null ? null : version.versionNo(),
                baseline == null ? "DRAFT" : version == null ? "REVIEW" : "VERSION", source, source.equals(expectedSource),
                fieldsMatch, differences.size() == beforeRelations, originalMatches,
                attachment == null ? null : attachmentName(actual, attachment), attachment == null ? null : cdss.attachmentUrl(attachment),
                actual.path("isStart").asText(null),
                actual.path("releaseStatus").asText(null), actual.path("validFlag").asText(null),
                origins.owns(draft.remoteId()), List.copyOf(differences), List.copyOf(issues));
    }

    private JsonNode savedSnapshot(SyncReviews.SavedVersion version) {
        try { return json.readTree(version.afterJson()); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Invalid saved business version", e);
        }
    }

    private List<String> qualityIssues(Knowledge draft, Material material, KnowledgeTemplates.Schema schema, JsonNode values,
                                       String source, JsonNode actual) {
        String summaryKey = templates.summaryKey(schema, material);
        String summary = display(values.path(summaryKey));
        var fields = new LinkedHashMap<String, String>();
        values.fields().forEachRemaining(entry -> {
            if (!summaryKey.equals(entry.getKey()) && !REFERENCES.equals(entry.getKey())) {
                fields.put(entry.getKey(), display(entry.getValue()));
            }
        });
        var issues = new ArrayList<>(workflow.manualQualityIssues(draft.typeCode(), material, summary, fields));
        if (KnowledgeText.hasWebAddress(source)) issues.add("业务来源机构含网址");
        if (KnowledgeText.commercial(source) || values.valueStream().map(this::display).anyMatch(KnowledgeText::commercial)) {
            issues.add("业务来源或正文含公司名称，请核对通用表述与权威出处");
        }
        if (KnowledgeText.collectorNote(actual.path("remark").asText(""))) issues.add("业务备注含采集过程信息");
        var urlFields = new ArrayList<String>();
        values.fields().forEachRemaining(entry -> {
            var value = entry.getValue();
            if (KnowledgeText.hasWebAddress(display(value)) || links(value).stream().anyMatch(KnowledgeText::hasWebAddress)) {
                urlFields.add(fieldLabel(schema, entry.getKey()));
            }
        });
        if (!urlFields.isEmpty()) issues.add("业务正文含网址（" + String.join("、", urlFields) + "）");
        if (!summary.equals(KnowledgeText.separate(summary, Map.of(), material).summary())) {
            issues.add("业务摘要含独立题录，需核对出处栏");
        }
        if (material.pdf() && fields.entrySet().stream().anyMatch(e -> !KnowledgeText.SOURCE.equals(e.getKey()) && !e.getValue().isBlank())) {
            issues.add("PDF 业务正文含结构化栏目");
        }
        if (List.of("8-1", "8-2").contains(draft.typeCode()) && relation(actual.path("itemIds")).isEmpty()) {
            issues.add("业务说明书缺少检验检查字典关联");
        }
        return issues;
    }

    private String fieldLabel(KnowledgeTemplates.Schema schema, String key) {
        return schema.fields().stream().filter(field -> field.id().equals(key)).map(KnowledgeTemplates.Field::label)
                .findFirst().orElse(REFERENCES.equals(key) ? "参考文献与原件" : "abstract".equals(key) ? "摘要" : key);
    }

    void verifyCreated(Knowledge draft, Material material, ObjectNode actual, boolean checkAttachment, boolean legacy) {
        var schema = workflow.schema(draft);
        var desired = templates.cdssContent(schema,material,draft.summary(),workflow.fields(draft)).path("content");
        var body = layout(actual);
        var result = checkAttachment ? receipt(draft, material, actual, null) : receipt(draft, material, actual, null, null, false);
        String currentRemark = actual.path("remark").asText("");
        boolean formVerified = legacy ? currentRemark.contains(marker(draft.id()))
                : currentRemark.isBlank() && KnowledgeText.businessSource(material, workflow.fields(draft).get(KnowledgeText.SOURCE))
                        .equals(actual.path("source").asText(""));
        if (!formVerified || !result.verified()
                || !trim(draft.knowledgeClass()).equals(actual.path("knowledgeClass").asText("")) || body == null) {
            throw new CdssClient.RemoteFailure("4.23 新增回读的标题、类别、摘要或原件与审核稿不一致");
        }
        for (var field : desired.properties()) {
            if (legacy && List.of(KnowledgeText.SOURCE, "organ").contains(field.getKey())) continue;
            if (material.businessAttachment() && REFERENCES.equals(field.getKey())
                    && restoreReferences(desired, body) == null) continue;
            if (!sameValue(field.getKey(),field.getValue(),body.path("content").path(field.getKey()))) {
                throw new CdssClient.RemoteFailure("4.23 未保存审核字段 " + field.getKey());
            }
        }
        workflow.relations(draft).forEach((key, values) -> {
            if (!values.stream().distinct().sorted().toList().equals(relation(actual.path(key)))) {
                throw new CdssClient.RemoteFailure("4.23 未保存已审核的" + relationLabel(key));
            }
        });
    }

    String restoreReferences(Plan plan, ObjectNode current) {
        return plan.uploadOriginal() ? restoreReferences(plan.form().get("content"), current) : null;
    }

    String restoreReferences(String expectedContent, ObjectNode current) {
        var expected = parseLayout(expectedContent);
        return expected == null ? null : restoreReferences(expected.path("content"), layout(current));
    }

    private String restoreReferences(JsonNode expectedFields, ObjectNode actual) {
        if (actual == null) return null;
        String oldReferences = valueText(expectedFields.path(REFERENCES));
        String newReferences = valueText(actual.path("content").path(REFERENCES));
        if (oldReferences.isBlank() || newReferences.contains(oldReferences)) return null;
        String merged = mergeReferences(newReferences, oldReferences);
        if (merged.equals(newReferences)) return null;
        actual.withObjectProperty("content").put(REFERENCES, merged);
        return actual.toString();
    }

    String readableAttachmentContent(ObjectNode current, String fallbackPath, String fallbackName) {
        if (trim(fallbackPath).isEmpty()) return null;
        ObjectNode document = layout(current);
        if (document == null) throw new CdssClient.RemoteFailure("4.23 知识正文格式不可识别，无法设置原件显示名称");
        ObjectNode content = document.withObjectProperty("content");
        JsonNode oldReferences = content.path(REFERENCES);
        var body = Jsoup.parseBodyFragment(valueText(oldReferences)).body();
        String href = CdssClient.attachmentHref(fallbackPath);
        String name = readableFileName(fallbackName);
        if (name.isBlank()) name = attachmentName(current, fallbackPath);
        String path = href.split("\\?", 2)[0];
        var links = body.select("a[href]").stream()
                .filter(link -> normalizedOriginalHref(link.attr("href")).split("\\?", 2)[0].equals(path)).toList();
        boolean changed = links.isEmpty();
        if (links.isEmpty()) body.appendElement("p").appendElement("a").attr("href", href).attr("target", "_blank").text(name);
        for (var link : links) {
            if (!href.equals(normalizedOriginalHref(link.attr("href"))) || !name.equals(link.text())) {
                link.attr("href", href).attr("target", "_blank").text(name);
                changed = true;
            }
        }
        var catalog = document.withArray("catalog");
        boolean newSection = !catalog.findValuesAsText("id").contains(REFERENCES);
        if (!changed && !newSection) return null;
        if (oldReferences instanceof ObjectNode wrapped && wrapped.path("content").isTextual()) {
            wrapped.put("content", body.html());
        } else {
            content.put(REFERENCES, body.html());
        }
        if (newSection) {
            catalog.addObject().put("id", REFERENCES).put("label", "参考文献与原件");
        }
        return document.toString();
    }

    String attachmentName(ObjectNode snapshot, String path) {
        return snapshot.path("attachments").valueStream().filter(row -> path.equals(row.path("path").asText()))
                .map(row -> readableFileName(row.path("name").asText())).filter(name -> !name.isBlank())
                .findFirst().orElseGet(() -> CdssClient.pdfFileName(path));
    }

    boolean originalLink(ObjectNode snapshot, String path) {
        if (path == null) return false;
        var document = layout(snapshot);
        if (document == null || !document.path("catalog").findValuesAsText("id").contains(REFERENCES)) return false;
        String expected = CdssClient.attachmentHref(path);
        String name = attachmentName(snapshot, path);
        return Jsoup.parseBodyFragment(valueText(document.path("content").path(REFERENCES))).select("a[href]").stream()
                .anyMatch(link -> expected.equals(normalizedOriginalHref(link.attr("href"))) && name.equals(link.text()));
    }

    private static String normalizedOriginalHref(String value) {
        String prefix = "/api/upload/view/";
        if (!value.startsWith(prefix)) return value;
        String[] parts = value.substring(prefix.length()).split("\\?", 2);
        try {
            return CdssClient.attachmentHref(parts[0]).split("\\?", 2)[0] + (parts.length == 2 ? "?" + parts[1] : "");
        } catch (org.springframework.web.server.ResponseStatusException e) {
            return value;
        }
    }

    boolean nativePdfPreview(ObjectNode snapshot, String path, String name) {
        var document = layout(snapshot);
        String expected = normalizedPdfPreview(pdfPreviewHref(path));
        return document != null && document.path("catalog").findValuesAsText("id").contains(REFERENCES)
                && Jsoup.parseBodyFragment(valueText(document.path("content").path(REFERENCES)))
                .select("a[href]").stream().anyMatch(link -> expected.equals(normalizedPdfPreview(link.attr("href")))
                        && "_blank".equals(link.attr("target")) && name.equals(link.text()));
    }

    boolean attachmentReferencesOnly(ObjectNode snapshot, boolean requireStoredNames) {
        var document = layout(snapshot);
        if (document == null) return false;
        var references = document.path("content").path(REFERENCES);
        if (!references.isTextual()) return false;
        var remaining = new LinkedHashMap<String, String>();
        for (var file : snapshot.path("attachments")) {
            String path = file.path("path").asText();
            if (path.isBlank() || remaining.put(normalizedPdfPreview(pdfPreviewHref(path)),CdssClient.pdfFileName(path)) != null) return false;
        }
        var body = Jsoup.parseBodyFragment(references.asText()).body();
        if (!body.ownText().isBlank() || remaining.isEmpty()) return false;
        for (var child : body.children()) {
            if (!"p".equals(child.normalName()) || child.attributesSize()!=0 || child.childrenSize()!=1
                    || !child.ownText().isBlank()) return false;
            var link = child.child(0);
            String name = remaining.remove(normalizedPdfPreview(link.attr("href")));
            if (!"a".equals(link.normalName()) || link.childrenSize()!=0 || name==null
                    || (requireStoredNames && !name.equals(link.text()))) return false;
        }
        return remaining.isEmpty();
    }

    private static String pdfPreviewHref(String path) {
        return "/api/upload/view/" + path + "?preview=1";
    }

    private static String normalizedPdfPreview(String href) {
        // The native body save can encode spaces and parentheses in generated preview URLs.
        return href.startsWith("/api/upload/view/knowledgeAffix/MedCollect/")
                && (href.endsWith(".pdf?preview=1") || href.endsWith(".docx?preview=1"))
                ? encodedPdfName(href) : href;
    }

    private static String encodedPdfName(String name) {
        return name.replace(" ", "%20").replace("(", "%28").replace(")", "%29");
    }

    boolean sameOutsidePdfLinks(ObjectNode before, ObjectNode after) {
        var previous = layout(before);
        var current = layout(after);
        if (previous == null || current == null) return false;
        previous = previous.deepCopy();
        current = current.deepCopy();
        previous.withObjectProperty("content").remove(REFERENCES);
        current.withObjectProperty("content").remove(REFERENCES);
        if (!previous.path("catalog").findValuesAsText("id").contains(REFERENCES)
                && current.path("catalog") instanceof ArrayNode catalog) {
            for (int index = 0; index < catalog.size(); index++) {
                if (REFERENCES.equals(catalog.get(index).path("id").asText())
                        && "参考文献与原件".equals(catalog.get(index).path("label").asText())) {
                    catalog.remove(index);
                    break;
                }
            }
        }
        var priorState = before.deepCopy();
        var currentState = after.deepCopy();
        var mutable = List.of("content", "attachments", "modifyTime");
        priorState.remove(mutable);
        currentState.remove(mutable);
        for (String key : List.of("source", "remark")) {
            if (priorState.path(key).asText("").isEmpty() && currentState.path(key).asText("").isEmpty()) {
                priorState.remove(key);
                currentState.remove(key);
            }
        }
        return priorState.equals(currentState) && previous.equals(current);
    }

    Map<String, String> attachmentReferenceForm(ObjectNode current, KnowledgeTemplates.Category category, String content) {
        var form = new LinkedHashMap<String, String>();
        form.put("name", current.path("name").asText());
        form.put("type", category.type());
        if (category.childType() != null) form.put("childType", category.childType());
        String knowledgeClass = current.path("knowledgeClass").asText("");
        if (!knowledgeClass.isBlank()) form.put("knowledgeClass", knowledgeClass);
        for (String key : List.of("source", "remark", "validFlag")) {
            if (current.hasNonNull(key)) form.put(key, current.path(key).asText());
        }
        form.put("content", content);
        for (String key : category.relations()) putRelations(form, Map.of(key, relation(current.path(key))));
        return form;
    }

    private boolean hasExtension(String path, String name, String extension) {
        return path.toLowerCase(Locale.ROOT).endsWith(extension) || trim(name).toLowerCase(Locale.ROOT).endsWith(extension);
    }

    private String readableFileName(String name) {
        String value = KnowledgeText.withoutWebAddresses(name).replace('\\', '/');
        int slash = value.lastIndexOf('/');
        if (slash >= 0) value = value.substring(slash + 1);
        if (value.matches("(?i)mc-[0-9a-f-]{36}-[0-9a-f]{64}\\.pdf")) return "";
        return value;
    }

    private String mergeReferences(String existing, String incoming) {
        List<String> entries = referenceEntries(existing);
        List<String> missing = referenceEntries(incoming).stream()
                .filter(entry -> entries.stream().noneMatch(present -> sameValue(REFERENCES,
                        json.getNodeFactory().textNode(entry), json.getNodeFactory().textNode(present)))).toList();
        return existing + String.join("", missing);
    }

    Map<String, String> createForm(Knowledge draft, Material material, KnowledgeTemplates.Schema schema) {
        var category = schema.category();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", draft.title());
        form.put("type", category.type());
        if (category.childType() != null) form.put("childType", category.childType());
        if (!trim(draft.knowledgeClass()).isBlank()) form.put("knowledgeClass", draft.knowledgeClass());
        form.put("source", KnowledgeText.businessSource(material, workflow.fields(draft).get(KnowledgeText.SOURCE)));
        form.put("remark", "");
        form.put("validFlag", "1");
        form.put("content", templates.cdssContent(schema, material, draft.summary(), workflow.fields(draft)).toString());
        putRelations(form, workflow.relations(draft));
        return form;
    }

    private void putRelations(Map<String, String> form, Map<String, List<String>> relations) {
        relations.forEach((key, ids) -> {
            if ("countyUseId".equals(key)) {
                if (!ids.isEmpty()) form.put(key, ids.getFirst());
            } else {
                for (int i = 0; i < ids.size(); i++) form.put(key + "[" + i + "]", ids.get(i));
            }
        });
    }

    private List<String> relation(JsonNode value) {
        if (value.isArray()) return value.valueStream().map(JsonNode::asText).filter(v -> !v.isBlank()).distinct().sorted().toList();
        return value.isValueNode() && !value.isNull() && !value.asText().isBlank() ? List.of(value.asText()) : List.of();
    }

    private String relationLabel(String key) {
        return switch (key) {
            case "icd10Ids" -> "ICD-10 关联";
            case "drugCodes" -> "药品关联";
            case "itemIds" -> "检验检查关联";
            case "operationIds" -> "手术关联";
            case "diseaseIds" -> "疾病关联";
            case "deptCode" -> "科室关联";
            case "countyUseId" -> "县用关联";
            case "nurseIds" -> "护理分类";
            case "treatmentIds" -> "治疗关联";
            case "ruleIds" -> "规则关联";
            default -> key;
        };
    }

    private void ensureField(ObjectNode merged, ObjectNode incoming, String key) {
        if (findField(merged.path("properties"), key) != null || findField(merged.path("catalog"), key) != null) return;
        for (String section : List.of("properties", "catalog")) {
            JsonNode field = findField(incoming.path(section), key);
            if (field != null) {
                var target = merged.get(section) instanceof ArrayNode array ? array : merged.putArray(section);
                var copy = (ObjectNode) field.deepCopy();
                copy.remove("children");
                target.add(copy);
                return;
            }
        }
    }

    private JsonNode findField(JsonNode nodes, String key) {
        for (JsonNode node : nodes) {
            if (key.equals(node.path("id").asText())) return node;
            JsonNode child = findField(node.path("children"), key);
            if (child != null) return child;
        }
        return null;
    }

    static String fingerprint(ObjectNode snapshot) { return sha(snapshot.toString()); }
    static String marker(String id) { return "[MC:" + id + "]"; }

    private String remoteDoi(JsonNode row) {
        ObjectNode body = layout(row);
        JsonNode fields = body == null ? json.createObjectNode() : body.path("content");
        return firstDoi(row.path("doi").asText(""), valueText(fields.path("doi")), valueText(fields.path("DOI")),
                valueText(fields.path("laiyuan")), valueText(fields.path("source")), row.path("source").asText(""),
                row.path("remark").asText(""));
    }

    private String doiOf(Knowledge draft, Material material) {
        return firstDoi(material.externalRef(), material.sourceUrl(), material.fetchedUrl(),
                workflow.fields(draft).get(KnowledgeText.SOURCE));
    }

    static String firstDoi(String... inputs) {
        for (String input : inputs) {
            String value = trim(input);
            if (value.indexOf('%') >= 0) {
                try { value = URLDecoder.decode(value, StandardCharsets.UTF_8); }
                catch (IllegalArgumentException ignored) { /* An ordinary percent sign need not be URL encoded. */ }
            }
            var matcher = DOI.matcher(value);
            if (matcher.find()) return matcher.group().toLowerCase(Locale.ROOT).replaceFirst("[.;]+$", "");
        }
        return "";
    }

    private ObjectNode layout(JsonNode document) {
        var value = document.path("content");
        return value instanceof ObjectNode object ? object : parseLayout(value.asText(""));
    }

    private ObjectNode parseLayout(String value) {
        if (!trim(value).startsWith("{")) return null;
        try {
            JsonNode parsed = json.readTree(value);
            return parsed instanceof ObjectNode object && object.path("content").isObject() ? object : null;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
    }

    private boolean sameValue(String field, JsonNode left, JsonNode right) {
        if (left.equals(right)) return true;
        return display(left).equals(display(right)) && comparedLinks(field, left).equals(comparedLinks(field, right))
                && structure(left).equals(structure(right));
    }

    private List<String> comparedLinks(String field, JsonNode node) {
        List<String> targets = links(node);
        if (!REFERENCES.equals(field)) return targets;
        return targets.stream().map(BusinessKnowledge::normalizedOriginalHref).toList();
    }

    private List<String> links(JsonNode node) {
        return Jsoup.parseBodyFragment(valueText(node)).select("a[href], img[src]").stream()
                .map(element -> element.hasAttr("href") ? element.attr("href") : element.attr("src")).toList();
    }

    private List<String> structure(JsonNode node) {
        return Jsoup.parseBodyFragment(valueText(node)).select("table, tr, th, td, ul, ol, li, sup, sub, del, s")
                .stream().map(element -> element.normalName() + ":" + element.text()).toList();
    }

    private List<String> referenceEntries(String html) {
        var body = Jsoup.parseBodyFragment(html).body();
        return body.childNodes().stream().map(node -> node.outerHtml()).filter(value -> !value.isBlank()).toList();
    }

    private String display(JsonNode value) {
        return Jsoup.parseBodyFragment(valueText(value)).text();
    }

    private String valueText(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return "";
        if (value.isValueNode()) return value.asText();
        return value.path("content").isTextual() ? value.path("content").asText() : value.toString();
    }

    private String differenceText(JsonNode value) {
        String text = display(value);
        List<String> targets = links(value).stream().filter(link -> !text.contains(link)).toList();
        return targets.isEmpty() ? text : text + "\n" + String.join("\n", targets);
    }

    private void add(List<Difference> list, String label, String before, String after) {
        if (!before.equals(after)) list.add(new Difference(label, before, after));
    }

    private String titleQuery(String title) {
        // Native name search is a literal LIKE; compare normalized full titles locally after finding a shared word.
        var words = Pattern.compile("[\\p{L}\\p{N}]+").matcher(Normalizer.normalize(trim(title), Normalizer.Form.NFKC));
        String longest = "";
        while (words.find()) if (words.group().length() > longest.length()) longest = words.group();
        return limit(longest,60);
    }

    private String titleKey(String title) {
        return Normalizer.normalize(trim(title), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private String manualStem(String title) {
        return Normalizer.normalize(trim(title), Normalizer.Form.NFKC).strip()
                .replaceFirst("(?:的)?(?:测定|检测|检查)$", "");
    }

    private String equivalentPart(String title, List<String> names) {
        return names.stream().filter(title::contains).max(Comparator.comparingInt(String::length)).orElse(null);
    }

    private String manualKey(String name) {
        String value = manualStem(name);
        for (var names : MANUAL_NAMES) {
            String found = equivalentPart(value, names);
            if (found != null) value = value.replace(found, names.getFirst());
        }
        // Preserve qualifiers such as IgG versus IgM, antigen panels, timing and positive/negative markers.
        return value.toLowerCase(Locale.ROOT).replaceAll("[\\s()（）]+", "");
    }
}
