package com.medcollect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:workflow;MODE=Oracle;DB_CLOSE_DELAY=-1",
        "medcollect.scheduling-enabled=true",
        "medcollect.cdss-user=workflow-fixture",
        "medcollect.cdss-password=test-password",
        "medcollect.cdss-sync-enabled=true",
        "medcollect.private-source-hosts=127.0.0.1"
})
@AutoConfigureMockMvc
class WorkflowIntegrationTest {
    @TempDir static Path originals;
    private static final ObjectMapper WIRE = new ObjectMapper();
    private static final AtomicInteger CREATES = new AtomicInteger();
    private static final AtomicInteger INTERRUPT_FIRST_CREATE_READ = new AtomicInteger();
    private static final AtomicReference<String> INTERRUPT_CREATE_RESPONSE = new AtomicReference<>();
    private static final AtomicReference<String> REJECT_ATTACHMENT = new AtomicReference<>();
    private static final Map<String, AtomicInteger> FILE_WRITES = new ConcurrentHashMap<>();
    private static final AtomicInteger BINDS = new AtomicInteger();
    private static final AtomicReference<Map<String, String>> SAVED_FORM = new AtomicReference<>();
    private static final Map<String,byte[]> REMOTE_FILES = new ConcurrentHashMap<>();
    private static final AtomicReference<String> MODEL_REQUEST = new AtomicReference<>();
    private static final AtomicReference<String> MODEL_MANUAL_SCOPE = new AtomicReference<>("GENERAL");
    private static volatile boolean allowTargetC;
    private static final AtomicInteger EMPTY_ANALYSIS = new AtomicInteger();
    private static final AtomicInteger SOURCE_ATTEMPTS = new AtomicInteger();
    private static final Map<String, String> AFFIXES = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, String>> BUSINESS_RECORDS = new ConcurrentHashMap<>();
    private static final AtomicInteger UPDATES = new AtomicInteger();
    private static final AtomicReference<String> INTERRUPT_UPDATE = new AtomicReference<>();
    private static final Map<String, List<String>> BUSINESS_AFFIXES = new ConcurrentHashMap<>();
    private static final Map<String, String> BUSINESS_AFFIX_IDS = new ConcurrentHashMap<>();
    private static final Map<String, String> BUSINESS_AFFIX_NAMES = new ConcurrentHashMap<>();
    private static final String OLD_VERSION_FILE = "knowledgeAffix/MedCollect/synthetic.pdf";
    private static volatile boolean referenceFailure;
    private static final String LIBRARY_ARTICLE = "fixture-literature-paper";
    private static final String TARGET_ID = "target-knowledge-id";
    private static final AtomicInteger EXPIRE_NEXT_AUTH = new AtomicInteger();
    private static final HttpServer REMOTE = remote();

    @Test
    void resolvesVerifiedMainlandSourceHostsToInstitutionNames() {
        var adicon = materialWithSource("www.adicon.com.cn");
        var greatmaster = materialWithSource("https://www.greatmaster.cn/project/show/1193.html");
        var zhaoqing = materialWithSource("jyk.eraweb.cn");
        var unknown = materialWithSource("https://unknown.example.org/page");

        assertThat(KnowledgeText.sourceLabel(adicon)).isEqualTo("艾迪康医学检验中心");
        assertThat(KnowledgeText.sourceLabel(greatmaster)).isEqualTo("大家检验集团股份有限公司");
        assertThat(KnowledgeText.sourceLabel(zhaoqing)).isEqualTo("肇庆市第一人民医院检验科");
        assertThat(KnowledgeText.sourceLabel(unknown)).isEmpty();
        assertThat(KnowledgeText.businessSource(adicon, "")).isEmpty();
        assertThat(KnowledgeText.businessSource(greatmaster, "资料由某某公司提供")).isEmpty();
        String authorityCitation = "中华医学会《示例检验共识》 https://cma.org.cn/example";
        assertThat(KnowledgeText.businessSource(adicon, authorityCitation)).isEqualTo("中华医学会");
        assertThat(KnowledgeText.businessCitation(adicon, authorityCitation)).isEqualTo("中华医学会《示例检验共识》");
        var published = new Records.Material("official-source", "fingerprint", "sha256", "输血相容性检测标准", "PDF", "standard.pdf",
                "application/pdf", 1, "https://www.nhc.gov.cn/standard.pdf", "https://www.nhc.gov.cn/standard.pdf",
                "www.nhc.gov.cn", null, null, null, null, null, Records.MaterialStatus.APPROVED, 0, 1, null, null, null, null);
        assertThat(KnowledgeText.businessSource(published, "")).isEqualTo("国家卫生健康委员会");
        assertThat(KnowledgeText.businessCitation(published, "")).contains("国家卫生健康委员会", "输血相容性检测标准").doesNotContain("nhc.gov.cn");
        assertThat(KnowledgeText.authority("国家超声医学质量控制中心等")).isTrue();
        assertThat(KnowledgeText.authority("黑龙江医药科学")).isTrue();
    }

    @Test
    void clearsLegacyCompanyAndMachineRemarkWithoutChangingOwnedMedicalContent() throws Exception {
        String remoteId = "legacy-publisher-host-target";
        String originalDraftId = createThroughCollector(remoteId, "8-1", "08");
        var stored = BUSINESS_RECORDS.get(remoteId);
        stored.put("source", "艾迪康医学检验中心");
        stored.put("remark", "来源于知识自动采集 " + BusinessKnowledge.marker(originalDraftId));
        var oldLayout = (com.fasterxml.jackson.databind.node.ObjectNode) WIRE.readTree(stored.get("content"));
        oldLayout.withObjectProperty("content").put("laiyuan", "<p>艾迪康医学检验中心《示例资料》</p>");
        stored.put("content", oldLayout.toString());
        String originalEndpoint = "/api/knowledge/" + originalDraftId;
        mvc.perform(post(originalEndpoint + "/metadata-revision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", currentRevision(originalEndpoint))))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        var draft = adminPost(originalEndpoint + "/metadata-revision", Map.of("revision", currentRevision(originalEndpoint)));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var review = postBody(endpoint + "/sync-review", Map.of("revision", draft.path("revision").asInt()));

        assertThat(review.path("operation").asText()).isEqualTo("UPDATE");
        assertThat(review.path("target").path("id").asText()).isEqualTo(remoteId);
        assertThat(review.path("target").path("collectorCreated").asBoolean()).isTrue();
        assertThat(review.path("differences").findValuesAsText("field")).containsExactly("来源机构", "资料出处", "业务备注");

        var approved = approve(endpoint, review);
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        await(endpoint, "knowledge", "SYNCED");
        assertThat(stored).containsEntry("id", remoteId).containsEntry("source", "").containsEntry("remark", "");
        oldLayout.withObjectProperty("content").remove("laiyuan");
        assertThat(WIRE.readTree(stored.get("content"))).isEqualTo(oldLayout);
        assertThat(getBody(endpoint + "/sync-versions").path("rows").get(0).path("operation").asText()).isEqualTo("UPDATE");
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("sourceMatches").asBoolean()).isTrue();
        assertThat(receipt.path("qualityIssues").valueStream().map(JsonNode::asText))
                .containsExactly("业务说明书缺少检验检查字典关联");
    }

    @Test
    void approvesAndSynchronizesPdfWithoutARecordedAuthority() throws Exception {
        String remoteId = "pdf-without-verified-citation";
        String summary = "示例文献摘要。";
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "示例原件.pdf", "application/pdf", pdf("Example without publication details")))
                .param("title", "collector-seed-" + remoteId)
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", summary));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "17", "knowledgeClass", "170506", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(review.path("operation").asText()).isEqualTo("CREATE");
        assertThat(review.path("similarityChecked").asBoolean()).isTrue();
        assertThat(review.path("qualityIssues")).isEmpty();
        assertThat(getBody(endpoint).path("deliverySource").asText()).isEmpty();

        var approved = approve(endpoint, review);
        assertThat(approved.path("status").asText()).isEqualTo("APPROVED");
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        assertThat(await(endpoint, "knowledge", "SYNCED").path("remoteId").asText()).isEqualTo(remoteId);
        assertThat(BUSINESS_RECORDS.get(remoteId)).containsEntry("source", "");
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("sourceMatches").asBoolean()).isTrue();
        assertThat(receipt.path("summaryMatches").asBoolean()).isTrue();
        assertThat(receipt.path("pdfMatches").asBoolean()).isTrue();
        assertThat(receipt.path("qualityIssues")).isEmpty();
    }

    @Test
    void readsAndDownloadsWordAndBindsTheReviewedOriginalToBusinessKnowledge() throws Exception {
        String remoteId = "word-original-attachment";
        String title = "collector-seed-" + remoteId;
        byte[] word;
        try (var document = new org.apache.poi.xwpf.usermodel.XWPFDocument(); var bytes = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("用于核对 Word 原件阅读、下载和同步的示例正文。");
            document.write(bytes);
            word = bytes.toByteArray();
        }
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "示例原件.docx",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", word))
                .param("title", title).with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        mvc.perform(get(material + "/original").param("preview", "true").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().contentType("text/plain;charset=UTF-8"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("示例正文")));
        mvc.perform(get(material + "/original").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().bytes(word));
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "Word 示例文献摘要。"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "17", "knowledgeClass", "170506", "useAi", false));
        String id = draft.path("id").asText();
        String endpoint = "/api/knowledge/" + id;
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "CREATE");
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        await(endpoint, "knowledge", "SYNCED");
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("attachmentMatches").asBoolean()).isTrue();
        assertThat(receipt.path("attachmentLinkMatches").asBoolean()).isTrue();
        assertThat(receipt.path("pdfMatches").isNull()).isTrue();
        String path = BUSINESS_AFFIXES.get(remoteId).getFirst();
        assertThat(path).endsWith(".docx");
        assertThat(REMOTE_FILES.get(path)).isEqualTo(word);
        var row = BUSINESS_RECORDS.get(remoteId);
        assertThat(WIRE.readTree(row.get("content")).path("content").path("references").asText())
                .contains("<a", CdssClient.attachmentHref(path)).doesNotContain("?preview=1");

        // Simulate a word record synchronized before originals were bound.
        var layout = (com.fasterxml.jackson.databind.node.ObjectNode) WIRE.readTree(row.get("content"));
        layout.withObjectProperty("content").remove("references");
        row.put("content", layout.toString());
        BUSINESS_AFFIXES.put(remoteId, List.of());
        var version = getBody(endpoint + "/sync-versions").path("rows").get(0).path("id").asText();
        var baseline = (com.fasterxml.jackson.databind.node.ObjectNode) getBody(endpoint + "/sync-versions/" + version).path("after");
        baseline.put("content", layout.toString());
        baseline.putArray("attachments");
        store.db().sql("UPDATE mc_sync_version SET after_json=:body WHERE id=:id")
                .param("body", baseline.toString(), java.sql.Types.CLOB).param("id", version).update();
        assertThat(getBody(endpoint + "/sync-receipt").path("attachmentMatches").asBoolean()).isFalse();
        int revision = currentRevision(endpoint);
        mvc.perform(post(endpoint + "/word-attachment").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", revision)))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        var fixed = adminPost(endpoint + "/word-attachment", Map.of("revision", revision));
        assertThat(fixed.path("versionNo").asInt()).isEqualTo(2);
        assertThat(fixed.path("businessId").asText()).isEqualTo(remoteId);
        assertThat(fixed.path("enabled").asText()).isEqualTo("0");
        assertThat(fixed.path("publication").asText()).isEqualTo("0");
        assertThat(BUSINESS_AFFIXES.get(remoteId)).containsExactly(path);
        assertThat(getBody(endpoint + "/sync-receipt").path("attachmentMatches").asBoolean()).isTrue();
        assertThat(adminPost(endpoint + "/word-attachment", Map.of("revision", currentRevision(endpoint)))
                .path("versionNo").asInt()).isEqualTo(2);
        mockNativeAttachmentLinks(row, List.of(path));
        assertThat(getBody(endpoint + "/sync-receipt").path("attachmentLinkMatches").asBoolean()).isFalse();
        assertThat(adminPost(endpoint + "/original-attachment", Map.of("revision", currentRevision(endpoint)))
                .path("versionNo").asInt()).isEqualTo(3);
        assertThat(getBody(endpoint + "/sync-receipt").path("attachmentLinkMatches").asBoolean()).isTrue();
        assertThat(BUSINESS_AFFIXES.get(remoteId)).containsExactly(path);
    }

    @Test
    void omitsGenericIndexerLabelFromPdfCitation() {
        var material = new Records.Material("source-test", "fingerprint", "sha256", "示例指南", "PDF", "示例指南.pdf",
                "application/pdf", 1, "https://example.org/source", null, "中华医学会核医学分会", "CNKI",
                null, null, null, null, Records.MaterialStatus.APPROVED, 0, 1, null, null, null, null);

        assertThat(KnowledgeText.citation(material)).isEqualTo("《示例指南》 · 中华医学会核医学分会");
        String citation = KnowledgeText.contentCitation(material,
                "《示例指南》；中国医学影像技术，2023，39(6)，DOI: 10.13929/j.issn.1003-3289.2023.06.001");
        assertThat(citation).doesNotContain("CNKI", "https://").contains("中国医学影像技术", "10.13929/j.issn.1003-3289.2023.06.001");
        assertThat(KnowledgeText.withoutWebAddresses("DOI: 10.19401/j.cnki.1007-3639.2022.05.011"))
                .isEqualTo("DOI: 10.19401/j.cnki.1007-3639.2022.05.011");
        assertThat(KnowledgeText.withoutWebAddresses("DOI: 10.3760/cma.j.cn311282-20221023-00589"))
                .isEqualTo("DOI: 10.3760/cma.j.cn311282-20221023-00589");
    }

    @Test
    void retainsCsvOriginalWhenOnlyItsReviewedKnowledgeIsSynchronized() throws Exception {
        byte[] bytes = "报告原文\n示例字段\n3,4".getBytes(StandardCharsets.UTF_8);
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "本地表格.csv", "text/csv", bytes))
                .param("title", "collector-seed-csv-knowledge")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        mvc.perform(get(material + "/original").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().bytes(bytes));
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "采集端保留的表格摘要。"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "CREATE");
        int uploads = FILE_WRITES.size();
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var synced = await(endpoint, "knowledge", "SYNCED");
        assertThat(synced.path("remoteId").asText()).isEqualTo("csv-knowledge");
        assertThat(BUSINESS_AFFIXES.getOrDefault("csv-knowledge", List.of())).isEmpty();
        assertThat(FILE_WRITES).hasSize(uploads);
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("summaryMatches").asBoolean()).isTrue();
        assertThat(receipt.path("attachmentUrl").isNull()).isTrue();
    }

    @Test
    void verifiesImageBytesAndLinkAndKeepsBusinessRecordUncreatedWhenUploadIsRejected() throws Exception {
        String remoteId = "verified-image-attachment";
        var image = new java.awt.image.BufferedImage(24, 16, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "PNG", output);
        byte[] bytes = output.toByteArray();
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "样例图片.png", "image/png", bytes))
                .param("title", "collector-seed-" + remoteId).with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        mvc.perform(get(material + "/original").param("preview", "true").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(bytes));
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "用于原件验收的图片摘要。"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "CREATE");
        String materialId = uploaded.path("materialId").asText();
        var sizeUpdate = "UPDATE mc_material SET size_bytes=:size WHERE id=:id";
        store.db().sql(sizeUpdate).param("size", 2_147_483_649L).param("id", materialId).update();
        try {
            mvc.perform(post(endpoint + "/sync").contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("revision", approved.path("revision").asInt())))
                    .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("2,147,483,648")));
            assertThat(BUSINESS_RECORDS).doesNotContainKey(remoteId);
        } finally {
            store.db().sql(sizeUpdate).param("size", bytes.length).param("id", materialId).update();
        }
        REJECT_ATTACHMENT.set(".png");
        try {
            postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
            var rejected = await(endpoint, "knowledge", "SYNC_FAILED");
            assertThat(rejected.path("remoteId").isNull()).isTrue();
            assertThat(BUSINESS_RECORDS).doesNotContainKey(remoteId);
            postBody(endpoint + "/sync", Map.of("revision", rejected.path("revision").asInt()));
            await(endpoint, "knowledge", "SYNCED");
        } finally {
            REJECT_ATTACHMENT.set(null);
        }
        String path = BUSINESS_AFFIXES.get(remoteId).getFirst();
        assertThat(REMOTE_FILES.get(path)).isEqualTo(bytes);
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("attachmentMatches").asBoolean()).isTrue();
        assertThat(receipt.path("attachmentLinkMatches").asBoolean()).isTrue();
        assertThat(receipt.path("attachmentUrl").asText()).endsWith(".png");
    }

    @Test
    void removesContactAddressesAndKeepsTheSourceLocatorInPdfCitation() {
        var material = new Records.Material("source-test", "fingerprint", "sha256", "示例指南", "PDF", "示例指南.pdf",
                "application/pdf", 1, "https://example.org/source", null, "示例学会", "contact@hospital.example.org.cn",
                "示例学会", null, "DOI 10.3760/cma.j.cn311282-20221023-00589", null,
                Records.MaterialStatus.APPROVED, 0, 1, null, null, null, null);

        assertThat(KnowledgeText.contentCitation(material, "示例学会《示例指南》，附表1，PDF第3页"))
                .isEqualTo("《示例指南》 · 示例学会 · DOI 10.3760/cma.j.cn311282-20221023-00589 · 附表1，PDF第3页");
        assertThat(KnowledgeText.hasWebAddress("mailto:contact@hospital.example.org.cn")).isTrue();
    }

    @Test
    void reclassifiesOnlyAnOwnedUnlinkedPdfAndResumesAfterItsGuideTypeIsSaved() throws Exception {
        String remote = "recategorized-guide";
        String title = "collector-seed-" + remote;
        var registered = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "评估指南.pdf", "application/pdf", pdf("Guide to quality assessment")))
                .param("title", title).param("sourceUrl", "https://example.org/guide-transport")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + registered.path("materialId").asText();
        fixtureAuthority(registered.path("materialId").asText());
        String summary = "本指南描述示例检查的适用范围、患者准备、影像判读和报告要求，并说明检查质量受设备和执行流程影响。受检者特征、既往检查和相关临床资料需要结合原件所述限定条件综合核对。实际操作应依据适用的制度和设备验证流程。";
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", summary));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "8-2", "knowledgeClass", "08", "useAi", false));
        String initial = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(initial + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var approved = compareAndApprove(initial, pending.path("revision").asInt(), "CREATE");
        postBody(initial + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var synced = await(initial, "knowledge", "SYNCED");
        assertThat(synced.path("remoteId").asText()).isEqualTo(remote);
        var row = BUSINESS_RECORDS.get(remote);
        row.put("isStart", "0");
        row.put("releaseStatus", "0");
        row.put("lockStatus", "0");
        row.put("content", row.get("content").replace(">评估指南.pdf<", ">CMA-83.pdf<"));

        int revision = synced.path("revision").asInt();
        var revisionInput = Map.of("revision", revision, "knowledgeClass", "170506");
        mvc.perform(post(initial + "/guide-revision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(revisionInput)).with(user("reviewer").roles("REVIEWER")).with(csrf()))
                .andExpect(status().isForbidden());
        var guide = adminPost(initial + "/guide-revision", revisionInput);
        assertThat(guide.path("typeCode").asText()).isEqualTo("17");
        assertThat(guide.path("updateTargetId").asText()).isEqualTo(remote);
        String endpoint = "/api/knowledge/" + guide.path("id").asText();
        var edited = putBody(endpoint, Map.of("revision", guide.path("revision").asInt(), "title", title,
                "summary", summary, "knowledgeClass", "170506", "fields", Map.of(),
                "relations", Map.of("icd10Ids", List.of("fixture-icd"))));
        pending = postBody(endpoint + "/submit", Map.of("revision", edited.path("revision").asInt()));
        var nativeGuide = new ConcurrentHashMap<>(Map.of("id","guide-duplicate","type","17","validFlag","1",
                "knowledgeClass","170506","name",title,"content",row.get("content")));
        BUSINESS_RECORDS.put("guide-duplicate", nativeGuide);
        expectConflict(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(nativeGuide.get("type")).isEqualTo("17");
        BUSINESS_RECORDS.remove("guide-duplicate");

        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(review.path("qualityIssues").size()).isZero();
        assertThat(review.path("operation").asText()).isEqualTo("UPDATE");
        assertThat(review.path("differences").findValuesAsText("field")).contains("业务类别", "ICD-10 关联", "PDF 显示名称");
        approved = approve(endpoint, review);
        INTERRUPT_UPDATE.set(remote);
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var failed = await(endpoint,"knowledge","SYNC_FAILED");
        assertThat(failed.path("syncPhase").asText()).isEqualTo("UPDATE_POSTING");
        assertThat(row).containsEntry("id", remote).containsEntry("type", "17").containsEntry("childType", "");
        postBody(endpoint + "/sync", Map.of("revision", failed.path("revision").asInt()));
        await(endpoint, "knowledge", "SYNCED");
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("remoteId").asText()).isEqualTo(remote);
        assertThat(receipt.path("versionNo").asInt()).isEqualTo(2);
        assertThat(receipt.path("categoryMatches").asBoolean()).isTrue();
        assertThat(receipt.path("relationsMatch").asBoolean()).isTrue();
        assertThat(receipt.path("pdfMatches").asBoolean()).isTrue();
        assertThat(WIRE.readTree(row.get("content")).path("content").path("references").asText())
                .contains("评估指南.pdf").doesNotContain("CMA-83.pdf");
    }

    @Test
    void checksAnOwnedGuideBeforeReplacingItsOnlyPdfAndPublishing() throws Exception {
        String remote = "verified-guide-replacement";
        String title = "collector-seed-"+remote;
        String summary = "本指南说明示例资料的范围和使用要求。";
        String originalId = uploadGuideFile(title,"Earlier guide PDF",summary);
        String original = "/api/materials/"+originalId;
        var draft = postBody(original+"/drafts",Map.of("typeCode","17","knowledgeClass","170506","useAi",false));
        String endpoint = "/api/knowledge/"+draft.path("id").asText();
        postBody(endpoint+"/submit",Map.of("revision",draft.path("revision").asInt()));
        var approved = compareAndApprove(endpoint,currentRevision(endpoint),"CREATE");
        postBody(endpoint+"/sync",Map.of("revision",approved.path("revision").asInt()));
        await(endpoint,"knowledge","SYNCED");

        var businessRow = BUSINESS_RECORDS.get(remote);
        businessRow.put("isStart","1");
        businessRow.put("releaseStatus","1");
        String release = endpoint+"/business-publication";
        int revision = currentRevision(endpoint);
        mvc.perform(post(release).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",revision,"action","STOP","note","检查原件")))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(endpoint+"/guide-quality-revision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",revision)))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
        assertThat(adminPost(release,Map.of("revision",revision,"action","STOP","note","核对更正原件"))
                .path("enabled").asInt()).isZero();
        mvc.perform(post(release).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",revision,"action","PUBLISH","note","未创建修订")))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());

        String replacementId = uploadGuideFile(title,"Corrected guide PDF",summary);
        var material = store.material(replacementId);
        mvc.perform(put("/api/materials/"+replacementId+"/provenance").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",material.revision(),"sha256",material.sha256(),
                        "sourceUrl",material.sourceUrl(),"publisher","中华口腔医学会")))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        String previousFile = BUSINESS_AFFIXES.get(remote).getFirst();
        var corrected = adminPost(endpoint+"/guide-quality-revision",Map.of("revision",revision,"replacementMaterialId",replacementId));
        String revised = "/api/knowledge/"+corrected.path("id").asText();
        String citation = "中华口腔医学会《示例指南》 T/CHSA 008—2020";
        putBody(revised,Map.of("revision",1,"title",title,"summary",summary,"fields",Map.of("laiyuan",citation),
                "relations",Map.of("icd10Ids",List.of("fixture-icd"))));
        postBody(revised+"/submit",Map.of("revision",currentRevision(revised)));
        var review = postBody(revised+"/sync-review",Map.of("revision",currentRevision(revised)));
        assertThat(review.path("operation").asText()).isEqualTo("UPDATE");
        assertThat(review.path("differences").findValuesAsText("field")).contains("PDF 原件","ICD-10 关联");
        approved = approve(revised,review);
        postBody(revised+"/sync",Map.of("revision",approved.path("revision").asInt()));
        await(revised,"knowledge","SYNCED");
        assertThat(BUSINESS_AFFIXES.get(remote)).hasSize(1).doesNotContain(previousFile);
        assertThat(REMOTE_FILES.get(previousFile)).isNotEmpty();
        assertThat(businessRow.get("content")).contains("T/CHSA 008").doesNotContain("example.org");
        assertThat(businessRow.get("isStart")).isEqualTo("0");
        var live = adminPost(revised+"/business-publication",Map.of("revision",currentRevision(revised),"action","PUBLISH","note","内容已核对"));
        assertThat(live.path("publication").asInt()).isEqualTo(1);
        assertThat(getBody(revised+"/sync-receipt").path("versionNo").asInt()).isEqualTo(2);

        String namedPath = BUSINESS_AFFIXES.get(remote).getFirst();
        assertThat(CdssClient.namedPdfPath(corrected.path("id").asText(),"氯化锶[89Sr]+指南.pdf",Support.sha(pdf("fixture"))))
                .endsWith("/氯化锶［89Sr］＋指南.pdf");
        String legacyPath = "knowledgeAffix/MedCollect/legacy-guide-name.pdf";
        String attachmentId = BUSINESS_AFFIX_IDS.get(namedPath);
        REMOTE_FILES.put(legacyPath,REMOTE_FILES.get(namedPath));
        BUSINESS_AFFIX_IDS.put(legacyPath,attachmentId);
        BUSINESS_AFFIX_NAMES.put(legacyPath,CdssClient.pdfFileName(namedPath));
        BUSINESS_AFFIXES.put(remote,List.of(legacyPath));
        var legacyContent = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(businessRow.get("content"));
        legacyContent.withObjectProperty("content").put("references", "<p><a href=\"/api/upload/view/"+legacyPath+
                "?preview=1\">"+CdssClient.pdfFileName(namedPath)+"</a></p>");
        businessRow.put("content",legacyContent.toString());
        var legacyVersion = (com.fasterxml.jackson.databind.node.ObjectNode) getBody(revised+"/sync-versions/"+
                review.path("id").asText()).path("after");
        legacyVersion.put("content",legacyContent.toString());
        ((com.fasterxml.jackson.databind.node.ObjectNode) legacyVersion.path("attachments").path(0)).put("path",legacyPath);
        store.db().sql("UPDATE mc_sync_version SET after_json=:body WHERE id=:id")
                .param("body",legacyVersion.toString(),java.sql.Types.CLOB).param("id",review.path("id").asText()).update();

        var repaired = adminPost(revised+"/pdf-preview-link",Map.of("revision",currentRevision(revised)));
        assertThat(repaired.path("versionNo").asInt()).isEqualTo(3);
        assertThat(repaired.path("enabled").asText()).isEqualTo("1");
        assertThat(repaired.path("publication").asText()).isEqualTo("1");
        assertThat(BUSINESS_AFFIXES.get(remote)).containsExactly(namedPath);
        assertThat(BUSINESS_AFFIX_IDS.get(namedPath)).isEqualTo(attachmentId);
        assertThat(businessRow.get("content")).contains("target=\\\"_blank\\\"");
        assertThat(getBody(revised+"/sync-receipt").path("fieldsMatch").asBoolean()).isTrue();
        assertThat(adminPost(revised+"/pdf-preview-link",Map.of("revision",currentRevision(revised)))
                .path("versionNo").asInt()).isEqualTo(3);

        String comparison = "protected-guide-for-duplicate-review";
        var protectedRow = new ConcurrentHashMap<>(businessRow);
        protectedRow.put("id",comparison);
        BUSINESS_RECORDS.put(comparison,protectedRow);
        BUSINESS_AFFIXES.put(comparison,List.of(previousFile));
        int revisedRevision = currentRevision(revised);
        adminPost(revised+"/business-publication",Map.of("revision",revisedRevision,"action","STOP","note","查重"));
        var remove = Map.of("revision",revisedRevision,"action","REMOVE_DUPLICATE","referenceId",comparison,"note","核对重复原件");
        mvc.perform(post(revised+"/business-publication").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(remove)).with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isConflict());
        assertThat(businessRow.get("validFlag")).isEqualTo("1");
        BUSINESS_AFFIXES.put(comparison,BUSINESS_AFFIXES.get(remote));
        var protectedBefore = Map.copyOf(protectedRow);
        assertThat(adminPost(revised+"/business-publication",remove).path("validFlag").asInt()).isEqualTo(-1);
        assertThat(adminPost(revised+"/business-publication",remove).path("validFlag").asInt()).isEqualTo(-1);
        assertThat(protectedRow).isEqualTo(protectedBefore);
    }

    private String uploadGuideFile(String title, String text, String summary) throws Exception {
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file","指南原件.pdf","application/pdf",pdf(text)))
                .param("title",title).param("sourceUrl","https://example.org/reviewed-guide.pdf")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String id = uploaded.path("materialId").asText();
        fixtureAuthority(id);
        postBody("/api/materials/"+id+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract",summary));
        return id;
    }

    @Test
    void sourceReviewDisclosesRemovedFieldsAndProtectsAnExistingNativeMatch() throws Exception {
        String remote = "source-review-replacement";
        String initial = "/api/knowledge/" + createThroughCollector(remote, "8-1", "08");
        var collectorRow = BUSINESS_RECORDS.get(remote);
        var oldContent = WIRE.readTree(collectorRow.get("content")).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) oldContent.path("content"))
                .put("referenceScope", "<p>Unsupported range from the old draft</p>");
        collectorRow.put("content", oldContent.toString());
        String previousNativeContent = collectorRow.get("content");
        var nativeRow = new ConcurrentHashMap<>(collectorRow);
        nativeRow.put("id", "source-review-native-match");
        nativeRow.put("remark", "Original native knowledge");
        BUSINESS_RECORDS.put(nativeRow.get("id"), nativeRow);

        var input = Map.of("revision", currentRevision(initial));
        mvc.perform(post(initial + "/content-revision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(input)).with(user("reviewer").roles("REVIEWER")).with(csrf()))
                .andExpect(status().isForbidden());
        var draft = adminPost(initial + "/content-revision", input);
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(review.path("target").path("id").asText()).isEqualTo(remote);
        assertThat(review.path("differences").findValuesAsText("field")).contains("参考范围");
        assertThat(review.path("related").get(0).path("id").asText()).isEqualTo(nativeRow.get("id"));
        expectConflict(endpoint + "/decision", Map.of("revision", currentRevision(endpoint), "approved", true,
                "reviewId", review.path("id").asText()));
        var reviewed = postBody(endpoint + "/decision", Map.of("revision", currentRevision(endpoint), "approved", true,
                "reviewId", review.path("id").asText(), "acceptSimilar", true));
        postBody(endpoint + "/sync", Map.of("revision", reviewed.path("revision").asInt()));
        await(endpoint, "knowledge", "SYNCED");
        assertThat(WIRE.readTree(collectorRow.get("content")).path("content").has("referenceScope")).isFalse();
        assertThat(nativeRow.get("content")).isEqualTo(previousNativeContent);
        var receipt = getBody(endpoint + "/sync-receipt");
        assertThat(receipt.path("versionNo").asInt()).isEqualTo(2);
        assertThat(receipt.path("fieldsMatch").asBoolean()).isTrue();
        BUSINESS_RECORDS.remove(nativeRow.get("id"));
    }

    private Records.Material materialWithSource(String sourceName) {
        return new Records.Material("source-test", "fingerprint", "sha256", "检验项目", "HTML", "项目.html",
                "text/html", 1, "https://example.org/source", null, sourceName, null, null, null, null, null,
                Records.MaterialStatus.APPROVED, 0, 1, null, null, null, null);
    }

    @Autowired MockMvc mvc;
    @Autowired jakarta.servlet.MultipartConfigElement multipartConfig;
    @Autowired ObjectMapper json;
    @Autowired Store store;
    @Autowired CollectionService collection;
    @Autowired SourceHttp sourceHttp;
    @Autowired BusinessKnowledge business;
    @Autowired KnowledgeWorkflow workflow;
    @Autowired ModelService modelService;
    @Autowired CdssClient cdssClient;
    @Autowired javax.sql.DataSource dataSource;

    @Test
    void removesLocalMaterialAndDraftAndPreventsRecapture() throws Exception {
        byte[] bytes="<html><title>Removal fixture</title><body>Document for removal</body></html>".getBytes(StandardCharsets.UTF_8);
        var upload=multipart("/api/materials/upload").file(new MockMultipartFile("file","removed.html","text/html",bytes))
                .param("sourceUrl","https://example.org/removal-fixture").with(user("collector").roles("ADMIN")).with(csrf());
        String id=body(mvc.perform(upload)).path("materialId").asText();
        var m=postBody("/api/materials/"+id+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract","Original"));
        var k=postBody("/api/materials/"+id+"/drafts",Map.of("typeCode","31","knowledgeClass","17","useAi",false));
        var path=originals.resolve(id.substring(0,2)).resolve(id);
        assertThat(path.resolve("original.html")).isRegularFile();
        var remove=delete("/api/materials/"+id).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",m.path("revision").asInt(),"reason","移除无用测试资料"))).with(csrf());
        mvc.perform(remove.with(user("reviewer").roles("REVIEWER"))).andExpect(status().isForbidden());
        mvc.perform(remove.with(user("collector").roles("ADMIN"))).andExpect(status().isNoContent());
        mvc.perform(remove.with(user("collector").roles("ADMIN"))).andExpect(status().isNoContent());
        mvc.perform(get("/api/materials/"+id+"/original").with(user("reviewer"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/knowledge/"+k.path("id").asText()).with(user("reviewer"))).andExpect(status().isNotFound());
        assertThat(path).doesNotExist();
        mvc.perform(upload).andExpect(status().isConflict());
    }

    @Test
    void removesOnlyUnsubmittedKnowledgeDraftsAndPreservesTheirOriginalMaterial() throws Exception {
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "draft-to-remove.txt", "text/plain", "Draft source".getBytes(StandardCharsets.UTF_8)))
                .param("title", "误分类的测试文献").with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true,
                "sourceAbstract", "用于验证未提交知识稿移除操作的摘要"));
        var draft = postBody("/api/materials/" + material + "/drafts",
                Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var payload = json.writeValueAsBytes(Map.of("revision", draft.path("revision").asInt(), "reason", "资料类型错误，重建为临床指南知识"));
        mvc.perform(delete(endpoint).contentType(MediaType.APPLICATION_JSON).content(payload)
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(endpoint).with(user("reviewer").roles("REVIEWER"))).andExpect(status().isNotFound());
        var materialDetail = getBody("/api/materials/" + material);
        assertThat(materialDetail.path("knowledge").path("total").asInt()).isZero();
        assertThat(materialDetail.path("events").findValuesAsText("action")).contains("KNOWLEDGE_DRAFT_REMOVED");
        assertThat(mvc.perform(get("/api/materials/{id}/original", material).with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).isEqualTo("Draft source");

        var retainedUpload = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "draft-pending.txt", "text/plain", "Pending source".getBytes(StandardCharsets.UTF_8)))
                .param("title", "已提交的文献").with(user("collector").roles("ADMIN")).with(csrf())));
        String retainedMaterial = retainedUpload.path("materialId").asText();
        postBody("/api/materials/" + retainedMaterial + "/decision", Map.of("revision", 1, "approved", true,
                "sourceAbstract", "用于验证待审稿不能被删除的摘要"));
        var pendingDraft = postBody("/api/materials/" + retainedMaterial + "/drafts",
                Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        var pending = postBody("/api/knowledge/" + pendingDraft.path("id").asText() + "/submit",
                Map.of("revision", pendingDraft.path("revision").asInt()));
        var pendingPayload = json.writeValueAsBytes(Map.of("revision", pending.path("revision").asInt(), "reason", "不得删除待审核知识稿"));
        mvc.perform(delete("/api/knowledge/" + pendingDraft.path("id").asText()).contentType(MediaType.APPLICATION_JSON)
                .content(pendingPayload).with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
    }

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry environment) {
        environment.add("medcollect.cdss-url", WorkflowIntegrationTest::base);
        environment.add("medcollect.model-base-url", () -> base() + "/v1");
        environment.add("medcollect.searx-url", WorkflowIntegrationTest::base);
        environment.add("medcollect.original-dir", () -> originals.toString());
    }

    @AfterAll
    static void stop() { REMOTE.stop(0); }

    @Test
    void rendersTheImageOfAnUploadedJbig2Scan() throws Exception {
        try (var scan = getClass().getResourceAsStream("/fixtures/jbig2-scan.pdf")) {
            assertThat(scan).isNotNull();
            var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                    .file(new MockMultipartFile("file","jbig2-scan.pdf","application/pdf",scan.readAllBytes()))
                    .with(user("collector").roles("ADMIN")).with(csrf())));
            String material = uploaded.path("materialId").asText();
            var page = mvc.perform(get("/api/materials/{id}/pdf-preview/1",material)
                    .with(user("reviewer").roles("REVIEWER")))
                    .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(page.getContentType()).isEqualTo("image/jpeg");
            var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(page.getContentAsByteArray()));
            assertThat(image).isNotNull();
            // The synthetic scan contains a black square surrounded by white.
            assertThat(image.getRGB(image.getWidth()/2,image.getHeight()/2) & 0xFF).isLessThan(25);
            assertThat(image.getRGB(image.getWidth()/6,image.getHeight()/6) & 0xFF).isGreaterThan(230);
        }
    }

    @Test
    void keepsPdfOriginalAndReconcilesInterruptedRemoteWrites() throws Exception {
        long fileLimit = 2_147_483_648L;
        var session = getBody("/api/session");
        assertThat(session.path("businessOriginalBytes").asLong()).isEqualTo(fileLimit);
        JsonNode limits = session.path("uploadLimits");
        assertThat(limits.path("fileBytes").asLong()).isEqualTo(fileLimit);
        assertThat(limits.path("pdfBytes").asLong()).isEqualTo(fileLimit);
        assertThat(limits.path("otherBytes").asLong()).isEqualTo(fileLimit);
        assertThat(multipartConfig.getMaxFileSize()).isEqualTo(fileLimit);
        assertThat(multipartConfig.getMaxRequestSize()).isEqualTo(fileLimit + 1024 * 1024);
        var oversized = new MockMultipartFile("file", "over-limit.csv", "text/csv", new byte[] {1}) {
            @Override public long getSize() { return fileLimit + 1; }
        };
        mvc.perform(multipart("/api/materials/upload").file(oversized).with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.message").value("单份原件最大 2 GB"));
        byte[] pdf = pdf();
        JsonNode uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "synthetic.pdf", "application/pdf", pdf))
                .param("sourceUrl", "https://example.org/literature/synthetic")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        fixtureAuthority(uploaded.path("materialId").asText());
        JsonNode before = getBody("/api/materials/" + material).path("material");
        assertThat(before.path("formatCode").asText()).isEqualTo("PDF");
        assertThat(before.path("rawText").isNull()).isTrue();
        Path original = storedPath(material);
        assertThat(original.getFileName().toString()).isEqualTo("original.pdf");
        assertThat(Files.readAllBytes(original)).isEqualTo(pdf);
        assertThat(Files.exists(original.resolveSibling("extracted.txt"))).isFalse();
        assertThat(getBody("/api/materials/"+material+"/pdf-preview/locate?q=sentence").path("page").asInt()).isOne();
        assertThat(getBody("/api/materials/"+material+"/pdf-preview/locate?q=absent").path("page").asInt()).isZero();
        var download = mvc.perform(get("/api/materials/{id}/original", material).with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(download).isEqualTo(pdf);
        var preview = mvc.perform(get("/api/materials/{id}/original", material).param("preview", "true")
                .with(user("reviewer").roles("REVIEWER"))).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(preview.getHeader("X-Frame-Options")).isEqualTo("SAMEORIGIN");
        assertThat(preview.getContentType()).isEqualTo("application/pdf");
        assertThat(preview.getContentAsByteArray()).isEqualTo(pdf);
        mvc.perform(get("/api/materials/{id}/original", material).param("preview", "true").header("Range", "bytes=0-4")
                .with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isPartialContent()).andExpect(content().bytes("%PDF-".getBytes(StandardCharsets.US_ASCII)));
        String pages = "/api/materials/" + material + "/pdf-preview";
        assertThat(getBody(pages).path("pages").asInt()).isOne();
        var page = mvc.perform(get(pages + "/1").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(page.getContentType()).isEqualTo("image/jpeg");
        var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(page.getContentAsByteArray()));
        assertThat(image.getHeight()).isBetween(300,1680);
        mvc.perform(get(pages + "/2").with(user("reviewer").roles("REVIEWER"))).andExpect(status().isBadRequest());
        mvc.perform(get(pages + "/1")).andExpect(status().isUnauthorized());

        mvc.perform(post("/api/materials/{id}/drafts", material).contentType(MediaType.APPLICATION_JSON)
                .content("{\"typeCode\":\"31\",\"knowledgeClass\":\"17\",\"useAi\":true}")
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isConflict());
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true));
        EMPTY_ANALYSIS.set(1);
        JsonNode draft = postBody("/api/materials/" + material + "/drafts",
                Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", true));
        String knowledge = draft.path("id").asText();
        assertThat(MODEL_REQUEST.get()).contains("PDF raw test sentence", "上一次未返回有效的摘要对象");
        assertThat(draft.path("summary").asText()).isEqualTo("Synthetic reviewed abstract");
        String endpoint = "/api/knowledge/" + knowledge;
        assertThat(getBody(endpoint).path("parsedEvidencePages")).isEmpty();
        mvc.perform(post(endpoint + "/sync").contentType(MediaType.APPLICATION_JSON)
                .content("{\"revision\":1}").with(user("reviewer").roles("REVIEWER")).with(csrf()))
                .andExpect(status().isConflict());

        JsonNode pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        JsonNode advice = postBody(endpoint + "/pre-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(advice.path("findings").path(0).asText()).contains("核对");
        assertThat(getBody(endpoint).path("knowledge").path("status").asText()).isEqualTo("PENDING");
        JsonNode approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "CREATE");
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        JsonNode uncertain = await(endpoint, "knowledge", "SYNC_FAILED");
        assertThat(uncertain.path("syncPhase").asText()).isEqualTo("CREATE_RECEIVED");
        assertThat(uncertain.path("remoteId").asText()).isEqualTo(TARGET_ID);
        assertThat(SAVED_FORM.get()).containsEntry("remark", "").containsEntry("source", "甲市人民医院");
        postBody(endpoint + "/sync", Map.of("revision", uncertain.path("revision").asInt()));
        JsonNode incomplete = await(endpoint, "knowledge", "SYNC_FAILED");
        assertThat(incomplete.path("remoteId").asText()).isEqualTo(TARGET_ID);
        assertThat(incomplete.path("syncPhase").asText()).isEqualTo("UPLOADED");
        String uploadPath = store.knowledge(knowledge).attachmentUrl();
        REMOTE_FILES.put(uploadPath,"%PDF-wrong native file".getBytes(StandardCharsets.US_ASCII));
        postBody(endpoint + "/sync", Map.of("revision", incomplete.path("revision").asInt()));
        var corrupt = await(endpoint,"knowledge","SYNC_FAILED");
        assertThat(corrupt.path("syncError").asText()).contains("校验值");
        assertThat(getBody(endpoint+"/sync-versions").path("total").asInt()).isZero();
        REMOTE_FILES.put(uploadPath,pdf);
        postBody(endpoint + "/sync", Map.of("revision", corrupt.path("revision").asInt()));
        JsonNode synced = await(endpoint, "knowledge", "SYNCED");
        assertThat(synced.path("remoteId").asText()).isEqualTo(TARGET_ID);
        assertThat(CREATES.get()).isEqualTo(1);
        assertThat(FILE_WRITES.get(uploadPath).get()).isOne();
        assertThat(uploadPath).contains("/" + knowledge + "-" + Support.sha(pdf) + "/").endsWith(".pdf");
        assertThat(BINDS.get()).isEqualTo(1);
        assertThat(REMOTE_FILES.get(uploadPath)).isEqualTo(pdf);
        assertThat(getBody(endpoint + "/sync-receipt").path("pdfMatches").asBoolean()).isTrue();
        assertThat(SAVED_FORM.get()).containsEntry("type", "31").containsEntry("knowledgeClass", "17");
        JsonNode syncedContent = json.readTree(SAVED_FORM.get().get("content"));
        assertThat(syncedContent.path("content").path("references").asText()).contains("target=\"_blank\"");
        assertThat(syncedContent.path("content").path("abstract").asText()).contains("Synthetic reviewed abstract");
        assertThat(syncedContent.path("content").fieldNames()).toIterable()
                .containsExactlyInAnyOrder("abstract", "laiyuan", "references");
        assertThat(syncedContent.toString()).doesNotContain("https://example.org/literature/synthetic", "example.org")
                .doesNotContain("PDF raw test sentence", "unapprovedMainBody");
    }

    @Test
    void continuesReviewWithoutAiAdviceAndSavesEvidenceOnThePendingVersion() throws Exception {
        String title = "Collection evidence continuation fixture";
        String doi = "10.5555/collection-evidence-fixture";
        var bytes = new ByteArrayOutputStream();
        try (var pdf = new PDDocument()) {
            writePdfPage(pdf, title, "A methodological introduction.");
            writePdfPage(pdf, "The study evidence selected for the synthetic abstract.");
            pdf.save(bytes);
        }
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file","review-evidence-fixture.pdf","application/pdf",bytes.toByteArray()))
                .param("title",title).param("sourceUrl","https://example.org/original/"+doi)
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String materialId = uploaded.path("materialId").asText();
        String material = "/api/materials/"+materialId;
        postBody(material+"/decision",Map.of("revision",1,"approved",true));
        var draft = postBody(material+"/drafts",Map.of("typeCode","31","knowledgeClass","17","useAi",true));
        String id = draft.path("id").asText();
        String endpoint = "/api/knowledge/"+id;
        var first = getBody(endpoint);
        assertThat(first.path("parsedEvidencePages").toString()).isEqualTo("[2]");
        assertThat(first.path("revisionEvidence").path("pagesSaved").asBoolean()).isFalse();
        assertThat(first.path("modelExcerpts").get(0).path("text").asText()).contains("study evidence selected");
        assertThat(first.path("deliverySource").asText()).isEmpty();
        var pending = postBody(endpoint+"/submit",Map.of("revision",1));
        assertThat(pending.path("status").asText()).isEqualTo("PENDING");
        var precheck = mvc.perform(post(endpoint+"/pre-review").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("revision",pending.path("revision").asInt())))
                        .with(user("reviewer").roles("REVIEWER")).with(csrf()))
                .andExpect(status().isBadGateway()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(precheck).contains("AI 知识审核响应达到输出上限").doesNotContain("整理摘要");
        var before = postBody(endpoint+"/sync-review",Map.of("revision",pending.path("revision").asInt()));
        assertThat(before.path("qualityIssues")).isEmpty();
        String citation = "甲市人民医院《"+title+"》 DOI "+doi+" https://example.org/original/"+doi;
        int revision = currentRevision(endpoint);
        var patched = putBody(endpoint+"/review-evidence",Map.of("revision",revision,"citation",citation,"evidencePages",List.of()));
        assertThat(patched.path("status").asText()).isEqualTo("PENDING");
        assertThat(patched.path("summary")).isEqualTo(draft.path("summary"));
        var reread = getBody(endpoint);
        assertThat(reread.path("revisionEvidence").path("pagesSaved").asBoolean()).isTrue();
        assertThat(reread.path("revisionEvidence").path("pages")).isEmpty();
        assertThat(reread.path("modelExcerpts")).isEqualTo(first.path("modelExcerpts"));
        assertThat(reread.path("syncReview").isNull()).isTrue();
        assertThat(reread.path("deliveryCitation").asText()).contains(doi).doesNotContain("https://", "example.org");
        assertThat(compareAndApprove(endpoint,patched.path("revision").asInt(),"CREATE").path("status").asText()).isEqualTo("APPROVED");

        fixtureAuthority(materialId);
        var automatic = postBody(material+"/drafts",Map.of("typeCode","31","knowledgeClass","17","useAi",true));
        var generated = getBody("/api/knowledge/"+automatic.path("id").asText());
        assertThat(generated.path("parsedCitation").path("citation").asText()).contains("甲市人民医院",doi);
        assertThat(generated.path("knowledge").path("summary").asText()).doesNotContain(doi,"甲市人民医院");
    }

    @Test
    void comparesByDoiAndRequiresReviewOfChangedBusinessVersion() throws Exception {
        String doi = "10.1234/collection.version-test";
        String source = "https://doi.org/" + doi;
        String target = "existing-journal-target";
        String duplicate = "existing-journal-duplicate";
        createThroughCollector(target, "31", "17");
        var original = businessRecord(target, "Original business title", source);
        BUSINESS_RECORDS.put(target, original);
        BUSINESS_RECORDS.put(duplicate, businessRecord(duplicate, "Another matching business title", source));

        JsonNode material = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                        "version.html", "text/html", "<html><title>Updated journal title</title><body>Article text</body></html>"
                                .getBytes(StandardCharsets.UTF_8)))
                .param("sourceUrl", source).with(user("collector").roles("ADMIN")).with(csrf())));
        String materialId = material.path("materialId").asText();
        fixtureAuthority(material.path("materialId").asText());
        postBody("/api/materials/" + materialId + "/decision", Map.of("revision", 1, "approved", true,
                "sourceAbstract", "Updated reviewed abstract"));
        JsonNode draft = postBody("/api/materials/" + materialId + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        JsonNode pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        int revision = pending.path("revision").asInt();
        mvc.perform(post(endpoint + "/decision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", revision, "approved", true)))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isConflict());

        JsonNode choices = postBody(endpoint + "/sync-review", Map.of("revision", revision));
        assertThat(choices.path("operation").asText()).isEqualTo("CHOOSE");
        assertThat(choices.path("candidates").size()).isEqualTo(2);
        var nativeMatch = postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint), "targetId", duplicate));
        assertThat(nativeMatch.path("operation").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(nativeMatch.path("target").path("collectorCreated").asBoolean()).isFalse();
        JsonNode compared = postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint), "targetId", target));
        assertThat(compared.path("operation").asText()).isEqualTo("UPDATE");
        assertThat(compared.path("target").path("collectorCreated").asBoolean()).isTrue();
        assertThat(compared.path("mayResetBusinessReview").asBoolean()).isTrue();
        assertThat(compared.path("target").path("basis").asText()).isEqualTo("DOI 一致");
        assertThat(compared.path("differences").toString()).contains("Old reviewed abstract", "Updated reviewed abstract");
        mvc.perform(post(endpoint + "/decision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", currentRevision(endpoint), "approved", true,
                        "reviewId", choices.path("id").asText())))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isConflict());
        approve(endpoint, compared);
        int updates = UPDATES.get();
        original.remove("knowledgeClass");
        postBody(endpoint + "/sync", Map.of("revision", currentRevision(endpoint)));
        assertThat(await(endpoint,"knowledge","PENDING").path("syncError").asText()).contains("类别");
        assertThat(UPDATES.get()).isEqualTo(updates);
        original.put("knowledgeClass","17");
        approve(endpoint, postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint),"targetId",target)));
        original.put("modifyTime", "4.23 changed after approval");
        postBody(endpoint + "/sync", Map.of("revision", currentRevision(endpoint)));
        JsonNode stale = await(endpoint, "knowledge", "PENDING");
        assertThat(stale.path("syncError").asText()).contains("重新对比");
        assertThat(UPDATES.get()).isEqualTo(updates);

        JsonNode refreshed = postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint), "targetId", target));
        JsonNode approved = approve(endpoint, refreshed);
        INTERRUPT_UPDATE.set(target);
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        JsonNode interrupted = await(endpoint, "knowledge", "SYNC_FAILED");
        assertThat(interrupted.path("syncPhase").asText()).isEqualTo("UPDATE_POSTING");
        postBody(endpoint + "/sync", Map.of("revision", interrupted.path("revision").asInt()));
        JsonNode synced = await(endpoint, "knowledge", "SYNCED");
        assertThat(synced.path("remoteId").asText()).isEqualTo(target);
        assertThat(UPDATES.get()).isEqualTo(updates + 1);
        assertThat(original.get("content")).contains("Updated reviewed abstract", "Keep business-only section");
        assertThat(original.get("isStart")).isEqualTo("0");
        assertThat(BUSINESS_RECORDS.get(duplicate).get("name")).isEqualTo("Another matching business title");

        JsonNode versions = getBody(endpoint + "/sync-versions");
        assertThat(versions.path("total").asLong()).isEqualTo(2);
        assertThat(versions.path("rows").get(1).path("operation").asText()).isEqualTo("CREATE");
        JsonNode version = versions.path("rows").get(0);
        assertThat(version.path("operation").asText()).isEqualTo("UPDATE");
        assertThat(version.path("reviewer").asText()).isEqualTo("reviewer");
        JsonNode history = getBody(endpoint + "/sync-versions/" + version.path("id").asText());
        assertThat(history.path("before").path("content").asText()).contains("Old reviewed abstract");
        assertThat(history.path("after").path("content").asText()).contains("Updated reviewed abstract");
        assertThat(history.path("after").path("isStart").asText()).isEqualTo("0");

        JsonNode next = postBody(endpoint + "/revisions", Map.of("revision", synced.path("revision").asInt()));
        assertThat(next.path("updateTargetId").asText()).isEqualTo(target);
        String nextEndpoint = "/api/knowledge/" + next.path("id").asText();
        JsonNode nextPending = postBody(nextEndpoint + "/submit", Map.of("revision", next.path("revision").asInt()));
        JsonNode nextApproved = compareAndApprove(nextEndpoint, nextPending.path("revision").asInt(), "SKIP");
        postBody(nextEndpoint + "/sync", Map.of("revision", nextApproved.path("revision").asInt()));
        JsonNode skipped = await(nextEndpoint, "knowledge", "SYNCED");
        assertThat(skipped.path("syncPhase").asText()).isEqualTo("SKIPPED");
        assertThat(UPDATES.get()).isEqualTo(updates + 1);
        assertThat(getBody(nextEndpoint + "/sync-versions").path("total").asLong()).isEqualTo(2);
    }

    @Test
    void matchesPdfGuidelineByDoiFromItsSeparatedCitationField() throws Exception {
        String title = "原发性醛固酮增多症临床应用共识";
        String doi = "10.8765/adrenal.consensus-2025";
        String target = "guideline-doi-target";
        var original = businessRecord(target, title, "https://example.org/old-source");
        original.put("type", "17");
        original.put("knowledgeClass", "170506");
        original.put("content", WIRE.writeValueAsString(Map.of("catalog", List.of(Map.of("id", "abstract", "label", "摘要"),
                        Map.of("id", "laiyuan", "label", "资料来源")), "properties", List.of(),
                "content", Map.of("abstract", "<p>Existing clinical summary</p>",
                        "laiyuan", "<p>协和医学杂志，2025，16(1)，DOI: " + doi + "</p>"))));
        BUSINESS_RECORDS.put(target, original);

        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "adrenal-consensus.pdf", "application/pdf", pdf()))
                .param("title", title).param("sourceUrl", "https://chinanm.cma.org.cn/art/2025/1/1/guide.html")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "17", "knowledgeClass", "170506", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var edited = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title", title,
                "summary", "本共识概述原发性醛固酮增多症的临床评估与诊疗要点，应用时应结合原文推荐和患者具体情况。",
                "fields", Map.of("laiyuan", "《" + title + "》；协和医学杂志，2025，16(1)，DOI: " + doi),
                "relations", Map.of(), "knowledgeClass", "170506"));
        var pending = postBody(endpoint + "/submit", Map.of("revision", edited.path("revision").asInt()));
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));

        assertThat(review.path("operation").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(review.path("target").path("id").asText()).isEqualTo(target);
        assertThat(review.path("target").path("basis").asText()).isEqualTo("DOI 一致");
        assertThat(review.path("target").path("collectorCreated").asBoolean()).isFalse();
    }

    @Test
    void listsGuidelinesSharingAChineseDiseaseTitlePrefixAsRelated() throws Exception {
        String target = "related-adrenal-guideline";
        String targetTitle = "2013+SIIA实践建议：原发性醛固酮增多症的临床管理";
        var original = businessRecord(target, targetTitle, "https://example.org/adrenal-guideline");
        original.put("type", "17");
        original.put("knowledgeClass", "170506");
        BUSINESS_RECORDS.put(target, original);

        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "cxcr4-consensus.pdf", "application/pdf", pdf()))
                .param("title", "原发性醛固酮增多症诊断中CXCR4受体显像的临床应用专家共识（2022）")
                .param("sourceUrl", "https://chinanm.cma.org.cn/art/2024/12/31/art_1367_59550.html")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "17", "knowledgeClass", "170506", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var edited = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title",
                "原发性醛固酮增多症诊断中CXCR4受体显像的临床应用专家共识（2022）",
                "summary", "本共识讨论CXCR4受体显像辅助原发性醛固酮增多症分型诊断的适用情形、结果判读及临床价值。",
                "fields", Map.of(), "relations", Map.of(), "knowledgeClass", "170506"));
        var pending = postBody(endpoint + "/submit", Map.of("revision", edited.path("revision").asInt()));
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));

        assertThat(review.path("operation").asText()).isEqualTo("CREATE");
        assertThat(review.path("related").findValuesAsText("id")).contains(target);
        assertThat(review.path("related").findValuesAsText("title")).contains(targetTitle);
    }

    @Test
    void reparsesCollectorOwnedRevisionFromOriginalAndPreservesBusinessTargetAndRelations() throws Exception {
        String target = "reparse-owned-target";
        try {
            String originalId = createThroughCollector(target, "8-1", "08");
            store.db().sql("UPDATE mc_knowledge SET relations_json=:relations WHERE id=:id")
                    .param("relations", "{\"itemIds\":[\"dictionary-item-keep\"]}", java.sql.Types.CLOB)
                    .param("id", originalId).update();
            var original = getBody("/api/knowledge/" + originalId).path("knowledge");

            var reparsed = postBody("/api/knowledge/" + originalId + "/reparse",
                    Map.of("revision", original.path("revision").asInt()));

            assertThat(reparsed.path("status").asText()).isEqualTo("DRAFT");
            assertThat(reparsed.path("updateTargetId").asText()).isEqualTo(target);
            assertThat(reparsed.path("modelName").asText()).isEqualTo("deepseek-flash");
            assertThat(reparsed.path("summary").asText()).isNotEqualTo(original.path("summary").asText());
            assertThat(reparsed.path("relations").path("itemIds").get(0).asText()).isEqualTo("dictionary-item-keep");
            assertThat(MODEL_REQUEST.get()).contains("sourceScope", "collector-seed-" + target);
        } finally {
            BUSINESS_RECORDS.remove(target);
            BUSINESS_AFFIXES.remove(target);
        }
    }

    @Test
    void keepsEarlierPdfAndRestoresReferencesAfterAttachingNewOriginal() throws Exception {
        String source = "https://doi.org/10.1234/collection.pdf-version";
        String target = "existing-pdf-target";
        createThroughCollector(target, "31", "17");
        var original = businessRecord(target, "PDF version target", source);
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(original.get("content"));
        body.withObjectProperty("content").put("references", "<p>Keep existing reference citation</p>");
        original.put("content", body.toString());
        BUSINESS_RECORDS.put(target, original);
        BUSINESS_AFFIXES.put(target, List.of(OLD_VERSION_FILE));

        byte[] originalBytes = pdf();
        byte[] previousBytes = pdf("Earlier PDF version");
        REMOTE_FILES.put(OLD_VERSION_FILE, previousBytes);
        JsonNode uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                        "synthetic.pdf", "application/pdf", originalBytes))
                .param("sourceUrl", source).param("title", "PDF version target")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        fixtureAuthority(uploaded.path("materialId").asText());
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true,
                "sourceAbstract", "Revised PDF abstract only"));
        JsonNode draft = postBody("/api/materials/" + material + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(review.path("differences").toString()).contains("PDF 原件", "SHA-256");
        var approved = approve(endpoint, review);
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var synced = await(endpoint, "knowledge", "SYNCED");
        assertThat(synced.path("remoteId").asText()).isEqualTo(target);
        String versionFile = store.knowledge(draft.path("id").asText()).attachmentUrl();
        assertThat(versionFile).contains("/" + draft.path("id").asText() + "-" + Support.sha(originalBytes) + "/")
                .endsWith("/PDF version target.pdf");
        assertThat(BUSINESS_AFFIXES.get(target)).containsExactly(OLD_VERSION_FILE, versionFile);
        assertThat(REMOTE_FILES.get(OLD_VERSION_FILE)).isEqualTo(previousBytes);
        assertThat(original.get("content")).contains("Keep existing reference citation", versionFile,
                "Revised PDF abstract only", "synthetic.pdf").doesNotContain("PDF raw test sentence");

        var next = postBody(endpoint + "/revisions", Map.of("revision", synced.path("revision").asInt()));
        String nextEndpoint = "/api/knowledge/" + next.path("id").asText();
        var nextPending = postBody(nextEndpoint + "/submit", Map.of("revision", next.path("revision").asInt()));
        var nextApproved = compareAndApprove(nextEndpoint, nextPending.path("revision").asInt(), "SKIP");
        postBody(nextEndpoint + "/sync", Map.of("revision", nextApproved.path("revision").asInt()));
        assertThat(await(nextEndpoint, "knowledge", "SYNCED").path("syncPhase").asText()).isEqualTo("SKIPPED");
        assertThat(BUSINESS_AFFIXES.get(target)).hasSize(2);
    }

    @Test
    void checksNormalizedTitleInCategoryAgainBeforeCreating() throws Exception {
        String title = "Legacy journal title check";
        String source = "https://example.org/literature/legacy-title";
        JsonNode uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                        "legacy-title.txt", "text/plain", "Public article content".getBytes(StandardCharsets.UTF_8)))
                .param("sourceUrl", source).param("title", title).with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        fixtureAuthority(uploaded.path("materialId").asText());
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true,
                "sourceAbstract", "Reviewed journal abstract"));
        var draft = postBody("/api/materials/" + material + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var outside = businessRecord("outside-selected-category", title, source);
        outside.put("knowledgeClass", "170103");
        BUSINESS_RECORDS.put("outside-selected-category", outside);
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(review.path("operation").asText()).isEqualTo("CREATE");
        assertThat(review.path("related").findValuesAsText("id")).contains("outside-selected-category");
        var approved = postBody(endpoint + "/decision", Map.of("revision",currentRevision(endpoint),"approved",true,
                "reviewId",review.path("id").asText(),"acceptSimilar",true));

        String target = "late-title-match";
        BUSINESS_RECORDS.put(target, businessRecord(target, "LEGACY-JOURNAL: TITLE CHECK!", source));
        int creates = CREATES.get();
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var stale = await(endpoint, "knowledge", "PENDING");
        assertThat(stale.path("syncError").asText()).contains("出现了匹配知识");
        assertThat(CREATES.get()).isEqualTo(creates);
        var compared = postBody(endpoint + "/sync-review", Map.of("revision", stale.path("revision").asInt()));
        assertThat(compared.path("target").path("id").asText()).isEqualTo(target);
        assertThat(compared.path("target").path("basis").asText()).isEqualTo("类别及标题一致");
    }

    @Test
    void assignsACatalogSubclassInQueuedParsingAndKeepsReviewClassificationEditable() throws Exception {
        String title = "Endocrine guide classification fixture";
        String doi = "10.5555/endocrine-guide-classification";
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file","classification.pdf","application/pdf",pdf("Endocrine study evidence from the original.")))
                .param("title",title).param("sourceUrl","https://example.org/original/"+doi)
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String materialId = uploaded.path("materialId").asText();
        String material = "/api/materials/"+materialId;
        fixtureAuthority(materialId);
        postBody(material+"/decision",Map.of("revision",1,"approved",true));
        String requestId = java.util.UUID.randomUUID().toString();
        var parse = Map.of("typeCode","17","useAi",true,"autoClass",true,"reuseExisting",true,"requestId",requestId);
        enqueue(material+"/parse-jobs",Map.of("entries",List.of(Map.of("label","临床指南 / 模型自动匹配子类","draft",parse))));
        var job = awaitParse(material+"/parse-jobs",requestId,"COMPLETED");
        String endpoint = "/api/knowledge/"+job.path("resultId").asText();
        var result = getBody(endpoint);
        assertThat(result.path("knowledge").path("knowledgeClass").asText()).isEqualTo("1705");
        assertThat(result.path("parsedClassification").path("path").asText()).contains("内分泌科");
        var prompt = json.readTree(json.readTree(MODEL_REQUEST.get()).path("messages").get(1).path("content").asText());
        assertThat(prompt.path("classChoices").findValuesAsText("code")).contains("1705","170506").doesNotContain("17");
        assertThat(postBody(material+"/drafts",parse).path("id").asText()).isEqualTo(requestId);

        var other = businessRecord("classified-guide-legacy","Earlier title with the same identifier","DOI "+doi);
        other.put("type","17");
        other.put("source","DOI "+doi);
        BUSINESS_RECORDS.put(other.get("id"),other);
        var pending = postBody(endpoint+"/submit", Map.of("revision",1));
        var review = postBody(endpoint+"/sync-review", Map.of("revision",pending.path("revision").asInt()));
        assertThat(review.path("operation").asText()).isEqualTo("CREATE");
        assertThat(review.path("related").get(0).path("basis").asText()).contains("其他子类", "DOI 一致");
        assertThat(review.path("target").isNull()).isTrue();
        int revision=currentRevision(endpoint);
        var suggestion=postBody(endpoint+"/classification-suggestion",Map.of("revision",revision));
        assertThat(suggestion.path("code").asText()).isEqualTo("1705");
        var corrected=putBody(endpoint+"/review-evidence",Map.of("revision",revision,"knowledgeClass","170506"));
        assertThat(corrected.path("id").asText()).isEqualTo(requestId);
        assertThat(corrected.path("status").asText()).isEqualTo("PENDING");
        assertThat(corrected.path("knowledgeClass").asText()).isEqualTo("170506");
        assertThat(corrected.path("summary")).isEqualTo(result.path("knowledge").path("summary"));
        assertThat(getBody(endpoint).path("syncReview").isNull()).isTrue();
        assertThat(postBody(material+"/drafts",parse).path("id").asText()).isEqualTo(requestId);
        var reuse = new LinkedHashMap<String,Object>(parse);
        reuse.put("requestId",java.util.UUID.randomUUID().toString());
        assertThat(postBody(material+"/drafts",reuse).path("id").asText()).isEqualTo(requestId);
        assertThat(BUSINESS_RECORDS.get(other.get("id"))).containsEntry("knowledgeClass","17");
    }

    @Test
    void keepsTheParsedDraftWhenTheProposedSubclassIsOutsideTheCatalog() throws Exception {
        String title = "Endocrine guide classification fixture without a valid class";
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file","unclassified.pdf","application/pdf",pdf("A different study excerpt.")))
                .param("title",title).with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/"+uploaded.path("materialId").asText();
        postBody(material+"/decision",Map.of("revision",1,"approved",true));
        var parsed=postBody(material+"/drafts",Map.of("typeCode","17","useAi",true));
        assertThat(parsed.path("knowledgeClass").isNull()).isTrue();
        assertThat(parsed.path("summary").asText()).isNotEmpty();
        String endpoint="/api/knowledge/"+parsed.path("id").asText();
        mvc.perform(post(endpoint+"/submit").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}")
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        var edited=putBody(endpoint,Map.of("revision",1,"knowledgeClass","1705","title",title,"summary",parsed.path("summary").asText()));
        assertThat(postBody(endpoint+"/submit",Map.of("revision",edited.path("revision").asInt())).path("status").asText()).isEqualTo("PENDING");
    }

    @Test
    void updatesManuallyMatchedLabKnowledgeWithNativeSubtypeAndAllDictionaryLinks() throws Exception {
        String id = "lab-target-audit";
        createThroughCollector(id, "8-1", "08");
        String doi = "https://doi.org/10.1234/outbound-lab-audit";
        var original = businessRecord(id,"Existing lab terminology","https://example.org/earlier-lab");
        original.put("type","8");
        original.put("childType","8-1");
        original.put("knowledgeClass","08");
        original.put("itemIds","lab-keep");
        var layout = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(original.get("content"));
        layout.withObjectProperty("content").put("references","<p>Original lab citation</p>");
        layout.withObjectProperty("content").put("clinicalMean", "<p>Legacy PDF field</p>");
        original.put("content",layout.toString());
        BUSINESS_RECORDS.put(id,original);
        BUSINESS_AFFIXES.put(id,List.of());
        JsonNode uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile(
                "file","synthetic.pdf","application/pdf",pdf())).param("sourceUrl",doi).param("title","External lab evidence")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        fixtureAuthority(uploaded.path("materialId").asText());
        postBody("/api/materials/"+material+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract","Reviewed lab abstract"));
        var draft = postBody("/api/materials/"+material+"/drafts",Map.of("typeCode","8-1","useAi",false));
        String endpoint = "/api/knowledge/"+draft.path("id").asText();
        draft = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title", draft.path("title").asText(),
                "summary", "本示例检验用于说明待测对象及其临床评估用途，结果需要结合患者表现和其他检查综合解释。标本采集、检测方法、报告参考范围和注意事项应以本次审核的实验室原件为依据。原件未提供的参考区间不作外推，应以本机构有效报告范围为准。",
                "fields", Map.of("sampleGather", "血清标本1 mL，按原件要求采集并保存",
                        "clinicalMean", "本示例检验结果用于辅助临床评估，应结合患者表现与其他检查结果解释。"),
                "relations", Map.of(), "knowledgeClass", draft.path("knowledgeClass").asText()));
        postBody(endpoint+"/submit",Map.of("revision",draft.path("revision").asInt()));
        var targets = getBody(endpoint+"/sync-targets?query=terminology");
        assertThat(targets.path("rows").get(0).path("id").asText()).isEqualTo(id);
        var review = postBody(endpoint+"/sync-review",Map.of("revision",currentRevision(endpoint),"manual",true,"targetId",id));
        assertThat(review.path("operation").asText()).isEqualTo("UPDATE");
        assertThat(review.path("differences").toString()).contains("临床意义", "Legacy PDF field");
        mvc.perform(post(endpoint+"/sync").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",currentRevision(endpoint))))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isConflict());
        var approved = approve(endpoint,review);
        postBody(endpoint+"/sync",Map.of("revision",approved.path("revision").asInt()));
        var synced = await(endpoint,"knowledge","SYNCED");
        assertThat(synced.path("remoteId").asText()).isEqualTo(id);
        assertThat(original).containsEntry("childType","8-1").containsEntry("itemIds","lab-keep")
                .containsEntry("name","Existing lab terminology");
        assertThat(original.get("content")).contains("Original lab citation", "本示例检验", "External lab evidence.pdf")
                .doesNotContain("血清标本1 mL", "本示例检验结果用于辅助临床评估", "Legacy PDF field", "clinicalMean");
        var receipt = getBody(endpoint+"/sync-receipt");
        assertThat(receipt.path("titleMatches").asBoolean() && receipt.path("pdfMatches").asBoolean()).isTrue();
        assertThat(receipt.path("baseline").asText()).isEqualTo("VERSION");
        assertThat(receipt.path("versionNo").asInt()).isEqualTo(2);
        assertThat(receipt.path("sourceMatches").asBoolean()).isTrue();
        assertThat(receipt.path("fieldsMatch").asBoolean()).isTrue();
        assertThat(receipt.path("relationsMatch").asBoolean()).isTrue();
        assertThat(receipt.path("originalMatches").asBoolean()).isTrue();
        var versions = getBody(endpoint+"/sync-versions");
        var version = getBody(endpoint+"/sync-versions/"+versions.path("rows").get(0).path("id").asText());
        assertThat(version.path("after").path("itemIds")).isEqualTo(version.path("before").path("itemIds"));
        var next = postBody(endpoint+"/revisions",Map.of("revision",synced.path("revision").asInt()));
        assertThat(next.path("title").asText()).isEqualTo("Existing lab terminology");

        var saved = Map.copyOf(original);
        try {
            original.put("source", "www.example.org");
            original.put("itemIds", "different-lab");
            var alteredLayout = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(original.get("content"));
            alteredLayout.withObjectProperty("content").put("clinicalMean", "<p>Unreviewed business content</p>");
            original.put("content", alteredLayout.toString());
            var altered = getBody(endpoint + "/sync-receipt");
            assertThat(altered.path("summaryMatches").asBoolean()).isTrue();
            assertThat(altered.path("sourceMatches").asBoolean()).isFalse();
            assertThat(altered.path("fieldsMatch").asBoolean()).isFalse();
            assertThat(altered.path("relationsMatch").asBoolean()).isFalse();
            assertThat(altered.path("differences").findValuesAsText("field")).contains("来源机构", "临床意义", "检验检查关联");
            assertThat(altered.path("qualityIssues").toString()).contains("业务来源机构含网址", "PDF 业务正文含结构化栏目");
        } finally {
            original.putAll(saved);
        }
    }

    private int currentRevision(String endpoint) throws Exception {
        return getBody(endpoint).path("knowledge").path("revision").asInt();
    }

    @Test
    void protectsNativePdfAcrossManualSelectionLegacyApprovalAndInterruptedUpload() throws Exception {
        String target = "native-readonly-pdf";
        var original = businessRecord(target, "Native journal for comparison", "https://example.org/native-pdf");
        BUSINESS_RECORDS.put(target, original);
        var m = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "protected.pdf", "application/pdf", pdf()))
                .param("title", "Manually matched publication").param("sourceUrl", "https://example.org/protected-pdf")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + m.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "New PDF abstract"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String id = draft.path("id").asText(), endpoint = "/api/knowledge/" + id;
        original.put("remark", BusinessKnowledge.marker(id));
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt(), "manual", true, "targetId", target));
        assertThat(review.path("operation").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(review.path("differences").toString()).contains("PDF 原件", "New PDF abstract");
        review = postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint)));
        assertThat(review.path("target").path("id").asText()).isEqualTo(target);
        int rev = currentRevision(endpoint);
        var decision = Map.of("revision", rev, "approved", true, "reviewId", review.path("id").asText());
        var sync = Map.of("revision", rev);
        int updates = UPDATES.get(), uploads = FILE_WRITES.size();
        expectConflict(endpoint + "/decision", decision);
        expectConflict(endpoint + "/sync", sync);
        // Simulate an outstanding plan issued by the previous application version.
        String serialized = store.db().sql("SELECT plan_json FROM mc_sync_review WHERE knowledge_id=:id").param("id", id).query(String.class).single();
        var old = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(serialized);
        old.put("operation", "UPDATE").put("uploadPdf", true);
        store.db().sql("UPDATE mc_sync_review SET plan_json=:plan WHERE knowledge_id=:id")
                .param("plan", old.toString(), java.sql.Types.CLOB).param("id", id).update();
        store.db().sql("UPDATE mc_knowledge SET status='PENDING' WHERE id=:id").param("id", id).update();
        expectConflict(endpoint + "/decision", decision);
        store.db().sql("UPDATE mc_knowledge SET status='APPROVED' WHERE id=:id").param("id", id).update();
        store.db().sql("UPDATE mc_sync_review SET reviewer='legacy',approved_at=1 WHERE knowledge_id=:id").param("id", id).update();
        expectConflict(endpoint + "/sync", sync);
        store.db().sql("UPDATE mc_knowledge SET status='SYNC_FAILED',remote_id=:target,sync_phase='UPLOADED' WHERE id=:id")
                .param("target", target).param("id", id).update();
        expectConflict(endpoint + "/sync", sync);
        try (var conn = dataSource.getConnection()) {
            var db = new liquibase.database.core.H2Database();
            db.setConnection(new liquibase.database.jvm.JdbcConnection(conn));
            new ProtectedReviewMigration().execute(db);
            db.commit();
        }
        var protectedDraft = getBody(endpoint);
        assertThat(protectedDraft.path("knowledge").path("status").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(protectedDraft.path("knowledge").path("syncPhase").asText()).isEqualTo("UPLOADED");
        assertThat(protectedDraft.path("syncReview").path("approved").asBoolean()).isFalse();
        assertThat(protectedDraft.path("syncReview").path("differences")).isEqualTo(review.path("differences"));
        assertThat(getBody(endpoint + "/sync-versions").path("total").asInt()).isZero();
        assertThat(UPDATES.get()).isEqualTo(updates);
        assertThat(FILE_WRITES).hasSize(uploads);
        assertThat(BUSINESS_AFFIXES.getOrDefault(target, List.of())).isEmpty();
        assertThat(original.get("content")).contains("Old reviewed abstract");
    }

    @Test
    void identicalNativeKnowledgeCanBeSkippedButCannotStartARevision() throws Exception {
        String target = "native-identical";
        var m = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "match.txt",
                        "text/plain", "Exact comparison".getBytes(StandardCharsets.UTF_8))).param("title", "Identical native journal")
                .param("sourceUrl", "https://example.org/native-identical").with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + m.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "Matched abstract"));
        var draft = postBody(material + "/drafts", Map.of("typeCode","31","knowledgeClass","17","useAi",false));
        var k = store.knowledge(draft.path("id").asText());
        var nativeRow = new ConcurrentHashMap<>(business.createForm(k, store.material(k.materialId()), workflow.schema(k)));
        nativeRow.put("id", target);
        nativeRow.put("remark", "Native knowledge");
        BUSINESS_RECORDS.put(target, nativeRow);
        String endpoint = "/api/knowledge/" + k.id();
        var pending = postBody(endpoint + "/submit", Map.of("revision", k.revision()));
        var approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "SKIP");
        int updates = UPDATES.get();
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var synced = await(endpoint, "knowledge", "SYNCED");
        assertThat(synced.path("syncPhase").asText()).isEqualTo("SKIPPED");
        assertThat(getBody(endpoint).path("canRevise").asBoolean()).isFalse();
        expectConflict(endpoint + "/revisions", Map.of("revision", synced.path("revision").asInt()));
        assertThat(UPDATES.get()).isEqualTo(updates);
        assertThat(getBody(endpoint + "/sync-versions").path("total").asInt()).isZero();
    }

    private void expectConflict(String endpoint, Object payload) throws Exception {
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isConflict());
    }

    private void fixtureAuthority(String materialId) {
        store.db().sql("UPDATE mc_material SET source_name=:source WHERE id=:id")
                .param("source", "甲市人民医院").param("id", materialId).update();
    }

    private String createThroughCollector(String remoteId, String type, String knowledgeClass) throws Exception {
        String title = "collector-seed-" + remoteId;
        var m = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "origin.txt",
                        "text/plain", title.getBytes(StandardCharsets.UTF_8))).param("sourceUrl", "https://example.org/seed/" + remoteId)
                .param("title", title).with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + m.path("materialId").asText();
        fixtureAuthority(m.path("materialId").asText());
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "Initial abstract"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", type, "knowledgeClass", knowledgeClass, "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        if ("8-1".equals(type)) {
            draft = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title", draft.path("title").asText(),
                    "summary", "本示例检验用于说明待测对象及其临床评估用途，结果需要结合患者表现和其他检查综合解释。标本采集、检测方法、报告参考范围和注意事项应以本次审核的实验室原件为依据。原件未提供的参考区间不作外推，应以本机构有效报告范围为准。",
                    "fields", Map.of("sampleGather", "血清标本，按原件要求采集并保存",
                            "clinicalMean", "本示例检验结果用于辅助临床评估，应结合患者表现与其他检查结果解释。"),
                    "relations", Map.of(), "knowledgeClass", knowledgeClass));
        }
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "CREATE");
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        assertThat(await(endpoint, "knowledge", "SYNCED").path("remoteId").asText()).isEqualTo(remoteId);
        assertThat(getBody(endpoint).path("canRevise").asBoolean()).isTrue();
        return draft.path("id").asText();
    }

    @Test
    void doesNotAdoptAnUnconfirmedBusinessIdFromAnIdenticalTitle() throws Exception {
        String target = "uncertain-create-without-a-remote-id";
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "receipt.txt",
                        "text/plain", "Reviewed source fixture".getBytes(StandardCharsets.UTF_8)))
                .param("title", "collector-seed-" + target).with(user("collector").roles("ADMIN")).with(csrf())));
        String mid = upload.path("materialId").asText();
        fixtureAuthority(mid);
        postBody("/api/materials/" + mid + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "Reviewed abstract"));
        var draft = postBody("/api/materials/" + mid + "/drafts", Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        var approved = compareAndApprove(endpoint, pending.path("revision").asInt(), "CREATE");
        INTERRUPT_CREATE_RESPONSE.set(target);
        postBody(endpoint + "/sync", Map.of("revision", approved.path("revision").asInt()));
        var uncertain = await(endpoint, "knowledge", "SYNC_FAILED");
        assertThat(uncertain.path("syncPhase").asText()).isEqualTo("POSTING");
        assertThat(uncertain.path("remoteId").isNull()).isTrue();
        assertThat(BUSINESS_RECORDS.get(target)).containsEntry("remark", "");
        expectConflict(endpoint + "/sync-reset", Map.of("revision", uncertain.path("revision").asInt(), "note", "核对保存日志"));
        assertThat(store.db().sql("SELECT COUNT(*) FROM mc_sync_origin WHERE remote_id=:id").param("id", target)
                .query(Integer.class).single()).isZero();
    }

    private JsonNode approve(String endpoint, JsonNode review) throws Exception {
        return postBody(endpoint + "/decision", Map.of("revision", currentRevision(endpoint), "approved", true,
                "reviewId", review.path("id").asText()));
    }

    private JsonNode compareAndApprove(String endpoint, int revision, String operation) throws Exception {
        JsonNode review = postBody(endpoint + "/sync-review", Map.of("revision", revision));
        assertThat(review.path("operation").asText()).isEqualTo(operation);
        return approve(endpoint, review);
    }

    private Map<String, String> businessRecord(String id, String title, String url) throws Exception {
        String content = WIRE.writeValueAsString(Map.of("catalog", List.of(Map.of("id", "abstract", "label", "摘要")),
                "properties", List.of(), "content", Map.of("abstract", "<p>Old reviewed abstract</p>",
                        "laiyuan", url, "customSection", "<p>Keep business-only section</p>")));
        return new ConcurrentHashMap<>(Map.of("id", id, "name", title, "type", "31", "knowledgeClass", "17",
                "remark", "existing import", "content", content, "isStart", "1"));
    }

    @Test
    void schedulesCollectionAndKeepsDuplicateRunProvenance() throws Exception {
        JsonNode task = body(mvc.perform(post("/api/tasks").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("name", "Synthetic source collection", "mode", "URL",
                        "queryText", base() + "/source", "captureMode", "SINGLE", "resultLimit", 1,
                        "intervalMinutes", 60, "enabled", true))).with(user("collector").roles("ADMIN")).with(csrf())));
        String id = task.path("id").asText();
        store.db().sql("UPDATE mc_task SET next_run_at = :now WHERE id = :id").param("now", store.now() - 1000)
                .param("id", id).update();
        collection.schedule();
        String firstRun = getBody("/api/tasks/" + id).path("runs").path(0).path("id").asText();
        JsonNode first = await("/api/runs/" + firstRun, "run", "SUCCEEDED");
        assertThat(first.path("newCount").asInt()).isEqualTo(1);
        assertThat(first.path("actor").asText()).isEqualTo("scheduler");

        JsonNode second = body(mvc.perform(post("/api/tasks/{id}/runs", id).with(user("collector").roles("ADMIN")).with(csrf())));
        String secondRun = second.path("id").asText();
        assertThat(await("/api/runs/" + secondRun, "run", "SUCCEEDED").path("duplicateCount").asInt()).isEqualTo(1);
        String material = getBody("/api/runs/" + secondRun).path("results").path(0).path("materialId").asText();
        JsonNode detail = getBody("/api/materials/" + material);
        assertThat(detail.path("runs").size()).isEqualTo(2);
        assertThat(detail.path("material").path("sourceUrl").asText()).isEqualTo(base() + "/source");
        assertThat(detail.path("material").path("rawText").asText()).contains("Fixture article text");
        Path original = storedPath(material);
        assertThat(original.getFileName().toString()).isEqualTo("original.html");
        assertThat(Files.readString(original)).contains("<article>Fixture article text</article>");
        assertThat(Files.readString(original.resolveSibling("extracted.txt"))).contains("Fixture article text");
        assertThat(mvc.perform(get("/api/materials/{id}/original", material).with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .isEqualTo(Files.readAllBytes(original));
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true));
        postBody("/api/materials/" + material + "/drafts",
                Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", true));
        assertThat(MODEL_REQUEST.get()).contains("Fixture article text");
    }

    @Test
    void checksTaskSourcesAndKeepsAccessResponsesOutOfTheOriginalLibrary() throws Exception {
        String readable = base() + "/target-check-paper";
        String forbidden = base() + "/target-check-denied";
        String challenge = base() + "/target-check-verification";
        String source = adminPost("/api/sources", Map.of("name", "地址检测来源", "url", readable,
                "enabled", true)).path("id").asText();
        String endpoint = "/api/tasks/check-target";
        var checkSource = Map.of("sourceId", source, "captureMode", "SINGLE");
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(checkSource))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        assertThat(adminPost(endpoint, checkSource).path("message").asText()).contains("可读取 HTML", "地址检测样本文献");
        assertThat(adminPost(endpoint, Map.of("url", base() + "/quality-list", "captureMode", "LINKS"))
                .path("message").asText()).contains("候选链接");
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("url", forbidden, "captureMode", "SINGLE")))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("HTTP 403")));
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("url", challenge, "captureMode", "LINKS")))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("访问验证页")));
        assertThat(getBody("/api/materials?query=地址检测样本文献").path("total").asInt()).isZero();

        var task = adminPost("/api/tasks", Map.of("name", "采集地址诊断", "mode", "URL", "captureMode", "SINGLE",
                "enabled", true, "resultLimit", 0, "sourceIds", List.of(source), "urls", List.of(forbidden, challenge)));
        var run = adminPost("/api/tasks/" + task.path("id").asText() + "/runs", null);
        String runPath = "/api/runs/" + run.path("id").asText();
        var done = await(runPath, "run", "PARTIAL");
        assertThat(done.path("newCount").asInt()).isOne();
        assertThat(done.path("failureCount").asInt()).isEqualTo(2);
        var results = getBody(runPath).path("results");
        assertThat(results.findValuesAsText("status")).containsExactlyInAnyOrder("CAPTURED", "FAILED", "FAILED");
        assertThat(results.findValuesAsText("note")).anyMatch(note -> note.contains("HTTP 403") && note.contains("手工上传"))
                .anyMatch(note -> note.contains("访问验证页"));
        assertThat(getBody("/api/materials?query=地址检测样本文献").path("total").asInt()).isOne();
        assertThat(getBody("/api/materials?query=百度安全验证").path("total").asInt()).isZero();
    }

    @Test
    void managesMultiTargetPlansAndCollectsOnlySelectedSearchResults() throws Exception {
        String source = adminPost("/api/sources", Map.of("name", "Test source directory", "url", base() + "/source-a",
                "enabled", true, "accessState", "AUTHORIZED")).path("id").asText();
        long once = store.now() + Duration.ofMinutes(10).toMillis();
        JsonNode task = adminPost("/api/tasks", Map.of("name", "Multiple targets", "mode", "URL",
                "sourceIds", List.of(source), "urls", List.of(base() + "/source-b"), "captureMode", "SINGLE",
                "resultLimit", 5, "enabled", true, "scheduleMode", "ONCE", "scheduleAt", once));
        String id = task.path("id").asText();
        assertThat(task.path("nextRunAt").asLong()).isEqualTo(once);
        assertThat(getBody("/api/sources/" + source).path("tasks").path("total").asInt()).isEqualTo(1);
        for (boolean enabled : List.of(false, true)) {
            mvc.perform(put("/api/sources/" + source + "/state").contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("enabled", enabled)))
                    .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
            assertThat(getBody("/api/sources/" + source).path("source").path("enabled").asBoolean()).isEqualTo(enabled);
        }
        assertThat(getBody("/api/sources/events").path("total").asInt()).isGreaterThanOrEqualTo(3);
        assertThat(getBody("/api/tasks?query=Multiple&mode=URL").path("total").asInt()).isEqualTo(1);
        JsonNode started = adminPost("/api/tasks/" + id + "/runs", null);
        JsonNode done = await("/api/runs/" + started.path("id").asText(), "run", "SUCCEEDED");
        assertThat(done.path("newCount").asInt()).isEqualTo(2);
        assertThat(getBody("/api/tasks/" + id).path("task").path("nextRunAt").asLong()).isEqualTo(once);

        store.db().sql("UPDATE mc_task SET next_run_at = :now WHERE id = :id")
                .params(Map.of("now", store.now() - 1, "id", id)).update();
        collection.schedule();
        JsonNode scheduled = getBody("/api/tasks/" + id).path("runs").path(0);
        assertThat(scheduled.path("actor").asText()).isEqualTo("scheduler");
        await("/api/runs/" + scheduled.path("id").asText(), "run", "SUCCEEDED");
        assertThat(getBody("/api/tasks/" + id).path("task").path("nextRunAt").isNull()).isTrue();

        JsonNode web = adminPost("/api/tasks", Map.of("name", "Select search results", "mode", "WEB", "queryText", "test",
                "captureMode", "SINGLE", "resultLimit", 5, "enabled", true, "intervalMinutes", 0, "selectResults", true));
        JsonNode searched = adminPost("/api/tasks/" + web.path("id").asText() + "/runs", null);
        String search = "/api/runs/" + searched.path("id").asText();
        assertThat(await(search, "run", "SUCCEEDED").path("newCount").asInt()).isZero();
        var candidates = getBody(search).path("results");
        assertThat(candidates).hasSize(2);
        assertThat(candidates.path(0).path("status").asText()).isEqualTo("CANDIDATE");
        assertThat(candidates.path(0).path("materialId").isNull()).isTrue();
        mvc.perform(post(search + "/capture").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("resultIds", List.of("foreign-candidate"))))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isBadRequest());
        JsonNode capture = adminPost(search + "/capture", Map.of("resultIds", List.of(candidates.path(0).path("id").asText())));
        JsonNode captured = await("/api/runs/" + capture.path("id").asText(), "run", "SUCCEEDED");
        assertThat(captured.path("parentRunId").asText()).isEqualTo(searched.path("id").asText());
        assertThat(captured.path("newCount").asInt()).isEqualTo(1);
    }

    @Test
    void sourceListShowsCreatorAndLastEditorFromRecordedEvents() throws Exception {
        String query = "/api/sources/page?query=AuditFixtureSource";
        var source = adminPost("/api/sources", Map.of("name", "AuditFixtureSource", "url", "https://example.org/source", "enabled", true));
        String id = source.path("id").asText();
        var first = getBody(query).path("rows").get(0);
        assertThat(first.path("createdBy").asText()).isEqualTo("collector");
        assertThat(first.path("createdAt").asLong()).isEqualTo(source.path("createdAt").asLong());
        assertThat(first.path("updatedAt").isNull()).isTrue();

        mvc.perform(put("/api/sources/" + id + "/state").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}").with(user("source-editor").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        var updated = getBody(query).path("rows").get(0);
        assertThat(updated.path("createdBy").asText()).isEqualTo("collector");
        assertThat(updated.path("updatedBy").asText()).isEqualTo("source-editor");
        assertThat(updated.path("updatedAt").asLong()).isGreaterThanOrEqualTo(first.path("createdAt").asLong());
        assertThat(updated.path("enabled").asBoolean()).isFalse();
    }

    @Test
    void archivesDisabledReferencedSourcesAndPreservesTaskHistoryAndOriginals() throws Exception {
        String name = "ArchiveSourceTaskFixture";
        String id = adminPost("/api/sources",Map.of("name",name,"url",base()+"/source-archive-original","enabled",true)).path("id").asText();
        String source = "/api/sources/"+id;
        var setup = Map.of("name",name,"mode","URL","sourceIds",List.of(id),"captureMode","SINGLE","resultLimit",1,"enabled",true);
        var task = adminPost("/api/tasks",setup);
        String taskPath = "/api/tasks/"+task.path("id").asText();
        var run = adminPost(taskPath+"/runs",null);
        String runPath = "/api/runs/"+run.path("id").asText();
        await(runPath,"run","SUCCEEDED");
        var runBefore = getBody(runPath);
        var result = runBefore.path("results").get(0);
        assertThat(result.path("sourceId").asText()).isEqualTo(id);
        String material = "/api/materials/"+result.path("materialId").asText();
        var original = getBody(material).path("material");
        var before = getBody(taskPath);

        mvc.perform(put(source+"/state").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete(source).with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
        mvc.perform(post(source+"/archive").with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        for (int i=0;i<2;i++) {
            mvc.perform(post(source+"/archive").with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        }
        var archived = getBody(source);
        assertThat(archived.path("source").path("archivedBy").asText()).isEqualTo("collector");
        assertThat(archived.path("tasks").path("total").asInt()).isOne();
        assertThat(archived.path("events").findValuesAsText("action")).containsExactly("SOURCE_ARCHIVED","UPDATED","CREATED");
        assertThat(getBody("/api/sources/page?query="+name).path("total").asInt()).isZero();
        assertThat(getBody("/api/sources/page?archived=true&query="+name).path("rows").get(0).path("id").asText()).isEqualTo(id);
        assertThat(getBody("/api/sources/choices").findValuesAsText("id")).doesNotContain(id);
        var after = getBody(taskPath);
        assertThat(after.path("task")).isEqualTo(before.path("task"));
        assertThat(after.path("runs")).isEqualTo(before.path("runs"));
        assertThat(after.path("sources").get(0).path("archivedAt").asLong()).isPositive();
        assertThat(getBody(runPath)).isEqualTo(runBefore);
        assertThat(getBody(material).path("material")).isEqualTo(original);
        mvc.perform(post("/api/tasks").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(setup))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
        mvc.perform(put(source+"/state").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());

        var rerouted = new LinkedHashMap<String,Object>(setup);
        rerouted.put("revision",task.path("revision").asInt());
        rerouted.put("sourceIds",List.of());
        rerouted.put("urls",List.of(base()+"/source-archive-replacement"));
        mvc.perform(put(taskPath).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(rerouted))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        assertThat(getBody(source).path("events").findValuesAsText("action")).contains("SOURCE_UNLINKED");
        assertThat(getBody(source).path("tasks").path("total").asInt()).isZero();
        mvc.perform(delete(source).with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void retainsSourceReferencesFromSelectedResultsAndLegacyOriginals() throws Exception {
        String candidateId = adminPost("/api/sources",Map.of("name","ArchiveCandidateFixture","url","https://example.org/archivable-candidate","enabled",false)).path("id").asText();
        var search = adminPost("/api/tasks",Map.of("name","ArchiveCandidate task","mode","WEB","queryText","fixture",
                "captureMode","SINGLE","resultLimit",2,"enabled",true,"selectResults",true));
        var run = adminPost("/api/tasks/"+search.path("id").asText()+"/runs",null);
        String path = "/api/runs/"+run.path("id").asText();
        await(path,"run","SUCCEEDED");
        var result = getBody(path).path("results").get(0);
        // Represent a candidate saved against the source by an older task configuration.
        store.db().sql("UPDATE mc_run_result SET source_id=:source WHERE id=:id").param("source",candidateId)
                .param("id",result.path("id").asText()).update();
        String originalUrl = "https://example.org/archivable-original";
        String originalId = adminPost("/api/sources",Map.of("name","LegacyOriginalArchiveFixture","url",originalUrl,"enabled",false)).path("id").asText();
        body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file","legacy-archive-source.txt",
                "text/plain","Archived source original".getBytes(StandardCharsets.UTF_8))).param("sourceUrl",originalUrl)
                .with(user("collector").roles("ADMIN")).with(csrf())));
        for (String id : List.of(candidateId,originalId)) {
            String source = "/api/sources/"+id;
            assertThat(getBody(source).path("source").path("historicalReference").asBoolean()).isTrue();
            assertThat(getBody(source).path("tasks").path("total").asInt()).isZero();
            mvc.perform(delete(source).with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
            mvc.perform(post(source+"/archive").with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        }
        assertThat(getBody(path).path("results").findValuesAsText("sourceId")).contains(candidateId);
    }

    @Test
    void onlyRemovesDisabledUnreferencedSourcesAndKeepsTheAuditLog() throws Exception {
        String id = adminPost("/api/sources",Map.of("name","UnusedSourceArchiveFixture","url","https://example.org/unused-archive-fixture","enabled",true)).path("id").asText();
        String source = "/api/sources/"+id;
        mvc.perform(delete(source).with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(source).with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
        mvc.perform(put(source+"/state").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        mvc.perform(post(source+"/archive").with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
        mvc.perform(delete(source).with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(source).with(user("collector").roles("ADMIN"))).andExpect(status().isNotFound());
        assertThat(getBody("/api/sources/events?size=100").path("rows").valueStream()
                .filter(e -> id.equals(e.path("entityId").asText())).map(e -> e.path("action").asText()).toList())
                .containsExactly("SOURCE_REMOVED","UPDATED","CREATED");
    }

    @Test
    void editingAnOriginalUpdatesItsMetadataAndClassificationAtomically() throws Exception {
        byte[] original = "Document metadata fixture".getBytes(StandardCharsets.UTF_8);
        String name = "ReviewOriginalFixture";
        var uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "metadata-edit.txt", "text/plain", original))
                .param("title", name).param("sourceUrl", "https://example.org/original-fixture")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String path = "/api/materials/" + uploaded.path("materialId").asText();
        var before = getBody(path).path("material");
        postBody(path + "/decision", Map.of("revision", before.path("revision").asInt(), "approved", true));
        var approved = getBody(path).path("material");
        assertThat(getBody("/api/materials?query=" + name + "&materialTypeId=material-other&domainId=other")
                .path("total").asInt()).isOne();
        var update = new java.util.LinkedHashMap<String,Object>();
        update.put("revision", approved.path("revision").asInt());
        update.put("title", name + " updated");
        update.put("authors", "Fixture editor");
        update.put("classifications", Map.of("DOMAIN", List.of("material-guideline")));
        mvc.perform(put(path + "/metadata").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(update))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isBadRequest());
        assertThat(getBody(path).path("material").path("title").asText()).isEqualTo(name);

        update.put("classifications", Map.of("MATERIAL", List.of("material-guideline")));
        var edited = body(mvc.perform(put(path + "/metadata").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(update)).with(user("collector").roles("ADMIN")).with(csrf())));
        assertThat(edited.path("title").asText()).isEqualTo(name + " updated");
        assertThat(edited.path("status").asText()).isEqualTo("APPROVED");
        assertThat(edited.path("sourceUrl").asText()).isEqualTo(before.path("sourceUrl").asText());
        assertThat(edited.path("sha256").asText()).isEqualTo(before.path("sha256").asText());
        assertThat(getBody("/api/materials?query=" + name + "&materialTypeId=material-other").path("total").asInt()).isZero();
        assertThat(getBody("/api/materials?query=" + name + "&materialTypeId=material-guideline").path("total").asInt()).isOne();
        mvc.perform(get(path + "/original").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().bytes(original));
        mvc.perform(put(path + "/metadata").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(update)).with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isConflict());
    }

    @Test
    void persistsClassificationFiltersAndAppliesVersionedTemplateRules() throws Exception {
        String classId = adminPost("/api/classifications", Map.of("groupCode", "MATERIAL", "name", "回归资料类型",
                "enabled", true, "displayOrder", 10)).path("id").asText();
        JsonNode uploaded = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "filter-fixture.txt", "text/plain", "Fixture review text".getBytes(StandardCharsets.UTF_8)))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        mvc.perform(put("/api/materials/classifications").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("groupCode", "MATERIAL", "materialIds", List.of(material),
                        "classIds", List.of(classId))))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isOk());
        assertThat(getBody("/api/materials?classId=" + classId).path("total").asInt()).isEqualTo(1);
        assertThat(getBody("/api/materials/" + material).path("classificationIds").path(0).asText()).isEqualTo(classId);

        String profile = "/api/template-profiles/31?knowledgeClass=17";
        var base = getBody(profile);
        String summaryField = base.path("summaryKey").asText();
        var first = body(mvc.perform(put(profile).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(
                Map.of("revision", 0, "rules", Map.of(summaryField, Map.of("instruction", "Fixture summary extraction rule", "required", true)))))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        assertThat(first.path("profileRevision").asInt()).isEqualTo(1);
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true));
        var draft = postBody("/api/materials/" + material + "/drafts",
                Map.of("typeCode", "31", "knowledgeClass", "17", "useAi", true));
        assertThat(MODEL_REQUEST.get()).contains("Fixture summary extraction rule");
        assertThat(draft.path("schema").path("profileRevision").asInt()).isEqualTo(1);
        body(mvc.perform(put(profile).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(
                Map.of("revision", 1, "rules", Map.of())))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        assertThat(getBody("/api/knowledge/" + draft.path("id").asText()).path("knowledge").path("schema")
                .path("profileRevision").asInt()).isEqualTo(1);
    }

    @Test
    void tracksScopedTasksOriginalsAndReviewAcrossTheWorkbench() throws Exception {
        String root = adminPost("/api/classifications", Map.of("groupCode", "SUBJECT", "name", "Fixture specialty",
                "enabled", true, "displayOrder", 18)).path("id").asText();
        String child = adminPost("/api/classifications", Map.of("groupCode", "SUBJECT", "name", "Fixture disease",
                "parentId", root, "enabled", true, "displayOrder", 10)).path("id").asText();
        String task = adminPost("/api/tasks", Map.of("name", "Scoped upload", "mode", "UPLOAD",
                "enabled", true, "captureMode", "SINGLE", "resultLimit", 1)).path("id").asText();
        assertThat(getBody("/api/tasks?query=Scoped&state=WAITING").path("total").asInt()).isEqualTo(1);
        String material = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file", "scoped.txt", "text/plain", "Scoped checklist".getBytes(StandardCharsets.UTF_8)))
                .param("taskId", task)
                .with(user("collector").roles("ADMIN")).with(csrf()))).path("materialId").asText();
        mvc.perform(put("/api/materials/classifications").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("groupCode", "SUBJECT", "materialIds", List.of(material),
                        "classIds", List.of(child)))).with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isOk());
        for (String id : List.of(root, child)) {
            assertThat(getBody("/api/dashboard?subjectId=" + id).path("unparsed").asInt()).isOne();
            JsonNode result = getBody("/api/tasks?state=SUCCEEDED&subjectId=" + id).path("rows").get(0);
            assertThat(result.path("id").asText()).isEqualTo(task);
            assertThat(result.path("mode").asText()).isEqualTo("UPLOAD");
            assertThat(result.path("latestRun").path("newCount").asInt()).isOne();
            var rows = getBody("/api/materials?acquireMode=UPLOAD&parsed=false&subjectId=" + id).path("rows");
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).path("classIds").toString()).contains(root,child);
        }
        assertThat(getBody("/api/tasks?untilTime=1&subjectId=" + child).path("total").asInt()).isZero();
        postBody("/api/materials/" + material + "/decision", Map.of("revision", 1, "approved", true));
        String draftUrl = "/api/materials/" + material + "/drafts";
        String requestId = java.util.UUID.randomUUID().toString();
        var input = Map.of("typeCode", "1", "useAi", false, "requestId", requestId);
        var draft = postBody(draftUrl, input);
        assertThat(postBody(draftUrl, input).path("id").asText()).isEqualTo(draft.path("id").asText());
        mvc.perform(post(draftUrl).with(user("reviewer").roles("REVIEWER")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("typeCode","6","useAi",false,"requestId",requestId))))
                .andExpect(status().isConflict());
        assertThat(getBody("/api/dashboard?subjectId=" + child).path("unparsed").asInt()).isZero();
        assertThat(getBody("/api/materials?subjectId=" + root + "&parsed=true").path("rows").get(0).path("knowledgeCount").asInt()).isOne();
        var review = getBody("/api/knowledge?human=DRAFT&sync=UNSYNCED&subjectId=" + root).path("rows");
        assertThat(review).hasSize(1);
        assertThat(review.get(0).path("id").asText()).isEqualTo(draft.path("id").asText());
        assertThat(getBody("/api/knowledge?human=APPROVED&subjectId=" + root).path("total").asInt()).isZero();
        postBody(draftUrl, Map.of("typeCode","6","useAi",false,"requestId",java.util.UUID.randomUUID().toString()));
        assertThat(getBody("/api/materials?subjectId=" + child).path("rows").get(0).path("knowledgeCount").asInt()).isEqualTo(2);
        assertThat(getBody("/api/knowledge?materialId=" + material).path("rows")).hasSize(2);
        String peer = adminPost("/api/classifications", Map.of("groupCode","SUBJECT","name","Second fixture",
                "parentId",root,"enabled",true,"displayOrder",20)).path("id").asText();
        var shift = put("/api/classifications/" + peer + "/position").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("peerId",child,"up",true,"revision",1)));
        mvc.perform(shift.with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        mvc.perform(shift.with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void collectsFiftyDistinctCandidatesAcrossSearchPages() throws Exception {
        var task = adminPost("/api/tasks", Map.of("name", "Paged search", "mode", "WEB", "queryText", "paged-fixture",
                "enabled", true, "captureMode", "SINGLE", "resultLimit", 50, "selectResults", true));
        String run = adminPost("/api/tasks/" + task.path("id").asText() + "/runs", null).path("id").asText();
        await("/api/runs/" + run, "run", "SUCCEEDED");
        assertThat(getBody("/api/runs/" + run).path("results")).hasSize(50);
        assertThat(getBody("/api/tasks?query=Paged").path("rows").get(0).path("latestRun").path("candidateCount").asInt()).isEqualTo(50);
    }

    @Test
    void keepsTaskCreatorAndFiltersUnlimitedDownloadsByDocumentType() throws Exception {
        var task = adminPost("/api/tasks",Map.of("name","分类下载回归","mode","URL","queryText",base()+"/source-filter",
                "enabled",true,"captureMode","SINGLE","resultLimit",0,"materialTypeIds",List.of("material-guideline")));
        String endpoint="/api/tasks/"+task.path("id").asText();
        assertThat(getBody(endpoint).path("materialTypeIds").get(0).asText()).isEqualTo("material-guideline");
        String run=adminPost(endpoint+"/runs",null).path("id").asText();
        await("/api/runs/"+run,"run","SUCCEEDED");
        assertThat(getBody("/api/runs/"+run).path("results").get(0).path("status").asText()).isEqualTo("FILTERED");
        assertThat(getBody("/api/tasks?query=分类下载回归").path("rows").get(0).path("createdBy").asText()).isEqualTo(task.path("createdBy").asText()).isNotBlank();
    }

    @Test
    void screensCategoryPagesAndNewsWhileKeepingFullPublicationTitlesAndAttachments() throws Exception {
        String task = adminPost("/api/tasks", Map.of("name","栏目筛选回归", "mode","URL", "captureMode","LINKS",
                "queryText",base()+"/quality-list", "enabled",true, "resultLimit",0)).path("id").asText();
        String run = adminPost("/api/tasks/"+task+"/runs",null).path("id").asText();
        await("/api/runs/"+run,"run","SUCCEEDED");
        var result = getBody("/api/runs/"+run);
        assertThat(result.path("run").path("newCount").asInt()).isEqualTo(3);
        assertThat(result.path("run").path("note").asText()).contains("已过滤 4 条");
        var rows = getBody("/api/materials?runId="+run).path("rows");
        assertThat(rows.findValuesAsText("title")).containsExactlyInAnyOrder("心血管研究完整题名", "医学检查须知", "quality-guide");
        assertThat(rows.findValuesAsText("revision")).containsOnly("1");
        var filtered = new ArrayList<JsonNode>();
        result.path("results").forEach(row -> { if ("FILTERED".equals(row.path("status").asText())) filtered.add(row); });
        assertThat(filtered).hasSize(4).allMatch(row -> !row.path("materialId").isTextual());
        assertThat(filtered.stream().map(row -> row.path("note").asText())).containsExactlyInAnyOrder(
                "站点首页、栏目或检索入口", "会务报道、名单、机构介绍或公告", "会务报道、名单、机构介绍或公告",
                "未找到足够的文献正文、引文或临床说明，确认有效后可按单一网址采集");

        String second = adminPost("/api/tasks/"+task+"/runs",null).path("id").asText();
        await("/api/runs/"+second,"run","SUCCEEDED");
        assertThat(getBody("/api/runs/"+second).path("run").path("duplicateCount").asInt()).isEqualTo(3);
        assertThat(getBody("/api/materials?runId="+second).path("total").asInt()).isZero();
    }

    @Test
    void reusesCrossSourceFilesAndHtmlBodiesAndLinksChangedPublications() throws Exception {
        var first = collectIdentity("/identity-primary");
        assertThat(first.path("status").asText()).isEqualTo("CAPTURED");
        String original = first.path("materialId").asText();
        String digest = getBody("/api/materials/"+original).path("material").path("sha256").asText();

        var sameFile = collectIdentity("/identity-file-mirror");
        assertThat(sameFile.path("materialId").asText()).isEqualTo(original);
        assertThat(sameFile.path("note").asText()).contains("原件指纹相同");
        var sameBody = collectIdentity("/identity-body-mirror");
        assertThat(sameBody.path("materialId").asText()).isEqualTo(original);
        assertThat(sameBody.path("note").asText()).contains("网页题名及正文指纹相同");
        assertThat(sameBody.path("url").asText()).endsWith("/identity-body-mirror");
        var saved = getBody("/api/materials/"+original);
        assertThat(saved.path("runs")).hasSize(3);
        assertThat(saved.path("material").path("sha256").asText()).isEqualTo(digest);
        assertThat(saved.path("material").path("sourceUrl").asText()).endsWith("/identity-primary");

        var revised = collectIdentity("/identity-body-mirror?utm_source=change");
        assertThat(revised.path("status").asText()).isEqualTo("CAPTURED");
        assertThat(revised.path("materialId").asText()).isNotEqualTo(original);
        assertThat(revised.path("note").asText()).contains("核对内容变化");
        var revisedDetail = getBody("/api/materials/"+revised.path("materialId").asText());
        assertThat(revisedDetail.path("relatedOriginals").get(0).path("id").asText()).isEqualTo(original);
        assertThat(revisedDetail.path("relatedOriginals").get(0).path("matchKind").asText()).isEqualTo("SAME_ORIGIN");
        assertThat(revisedDetail.path("material").path("status").asText()).isEqualTo("PENDING");

        var doi = collectIdentity("/identity-doi-version");
        assertThat(doi.path("status").asText()).isEqualTo("CAPTURED");
        var doiDetail = getBody("/api/materials/"+doi.path("materialId").asText());
        assertThat(doiDetail.path("relatedOriginals").findValuesAsText("matchKind")).containsOnly("SAME_DOI");

        mvc.perform(post("/api/materials/"+original+"/archive").contentType(MediaType.APPLICATION_JSON)
                .content("{\"revision\":1,\"reason\":\"归档原文\"}").with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isNoContent());
        var archived = collectIdentity("/identity-primary?utm_source=old");
        assertThat(archived.path("materialId").asText()).isEqualTo(original);
        assertThat(archived.path("note").asText()).contains("已归档");
    }

    private JsonNode collectIdentity(String path) throws Exception {
        var task = adminPost("/api/tasks",Map.of("name","重复原文回归 "+path,"mode","URL", "captureMode","SINGLE",
                "queryText",base()+path,"resultLimit",1,"enabled",true));
        String id = adminPost("/api/tasks/"+task.path("id").asText()+"/runs",null).path("id").asText();
        await("/api/runs/"+id,"run","SUCCEEDED");
        return getBody("/api/runs/"+id).path("results").get(0);
    }

    @Test
    void rejectsASecondIdenticalSubmissionWhileAcceptingRevisedKnowledge() throws Exception {
        String material = uploadGuideFile("重复审核测试指南", "Unique repeat review test source", "用于重复送审核对的摘要。");
        String drafts = "/api/materials/"+material+"/drafts";
        var settings = Map.of("typeCode","31","knowledgeClass","17","useAi",false);
        var first = postBody(drafts,settings);
        var second = postBody(drafts,settings);
        String path = "/api/knowledge/"+second.path("id").asText();
        String existing = "/api/knowledge/"+first.path("id").asText();
        assertThat(postBody(existing+"/submit",Map.of("revision",1)).path("status").asText()).isEqualTo("PENDING");
        assertThat(getBody(path).path("duplicateDraft").path("id").asText()).isEqualTo(first.path("id").asText());
        expectConflict(path+"/submit",Map.of("revision",1));
        var updated = body(mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",1,"title",second.path("title").asText(),"summary","已核对实际正文变化的新版摘要。")))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())));
        assertThat(getBody(path).path("duplicateDraft").isNull()).isTrue();
        assertThat(postBody(path+"/submit",Map.of("revision",updated.path("revision").asInt())).path("status").asText()).isEqualTo("PENDING");
    }

    @Test
    void mergesIdenticalPdfSourcesAndRetainsTheirIndividualAuditHistories() throws Exception {
        String name = "相同 PDF 合并验收指南";
        String main = uploadGuideFile(name, "Duplicate source merge test", "用于核对合并中保留审核与同步记录。");
        String source = Support.id();
        var bytes = Files.readAllBytes(storedPath(main));
        String stored = new OriginalFiles(originals.toString()).write(source,"PDF",bytes,null);
        // Simulate a copy collected before cross-source fingerprint deduplication.
        store.db().sql("""
                INSERT INTO mc_material (id,fingerprint,sha256,title,format_code,file_name,mime_type,size_bytes,
                    source_url,source_name,source_abstract,status,captured_at,revision)
                SELECT :source,:fingerprint,sha256,title,format_code,file_name,mime_type,size_bytes,
                    'https://example.org/other-copy.pdf','核对合并的另一个来源',source_abstract,status,captured_at,1
                FROM mc_material WHERE id=:main
                """).param("main",main).param("source",source).param("fingerprint",Support.sha(source)).update();
        store.db().sql("INSERT INTO mc_original (material_id,original_path) VALUES (:id,:path)")
                .param("id",source).param("path",stored).update();
        store.db().sql("INSERT INTO mc_material_class (material_id,class_id) VALUES (:id,'domain-exam')")
                .param("id",source).update();
        var guideSettings = Map.of("typeCode","31","knowledgeClass","17","useAi",false);
        var examSettings = Map.of("typeCode","8-2","knowledgeClass","08","useAi",false);
        String canonical = "/api/materials/"+main;
        String merged = "/api/materials/"+source;
        String guide = postBody(canonical+"/drafts",guideSettings).path("id").asText();
        String exam = postBody(merged+"/drafts",examSettings).path("id").asText();
        store.db().sql("""
                UPDATE mc_knowledge SET title='影像检查回归项目',status='SYNCED',remote_id='merge-fixture', relations_json=:relations
                WHERE id=:id
                """).param("id",exam).param("relations","{\"itemIds\":[\"exam-fixture\"]}",java.sql.Types.CLOB).update();
        store.event("KNOWLEDGE",exam,"APPROVED","reviewer","既有审核日志");
        store.db().sql("""
                INSERT INTO mc_sync_version (id,knowledge_id,remote_id,version_no,operation,after_json,changes_json,reviewer,approved_at,synced_at)
                VALUES (:id,:exam,'merge-fixture',1,'CREATE','{}','[]','reviewer',:time,:time)
                """).param("id",Support.id()).param("exam",exam).param("time",store.now()).update();
        String listing = "/api/knowledge/"+exam;
        var history = getBody(listing);
        var versions = getBody(listing+"/sync-versions");
        var inputs = Map.of("sourceId",source,"sourceRevision",1,"revision",getBody(canonical).path("material").path("revision").asInt(),
                "reason","同一 PDF 保留两个知识用途");
        byte[] request = json.writeValueAsBytes(inputs);
        mvc.perform(post(canonical+"/merge").contentType(MediaType.APPLICATION_JSON).content(request)
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        for (int attempt=0; attempt<2; attempt++) {
            mvc.perform(post(canonical+"/merge").contentType(MediaType.APPLICATION_JSON).content(request)
                    .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        }
        var combined = getBody(canonical);
        assertThat(combined.path("knowledge").path("rows").findValuesAsText("id")).containsExactlyInAnyOrder(exam,guide);
        assertThat(combined.path("classificationIds").toString()).contains("domain-exam");
        assertThat(combined.path("events").findValuesAsText("action")).containsOnlyOnce("ORIGINAL_MERGED");
        var active = getBody("/api/materials?query="+name);
        assertThat(active.path("rows").findValuesAsText("id")).containsExactly(main);
        assertThat(active.path("rows").get(0).path("knowledgeCount").asInt()).isEqualTo(2);
        assertThat(getBody("/api/materials?query="+name+"&domainId=domain-exam").path("total").asInt()).isOne();
        assertThat(getBody("/api/knowledge?materialId="+main).path("rows").findValuesAsText("materialId")).containsOnly(main);
        assertThat(getBody(listing+"/siblings").path("rows").findValuesAsText("id")).containsExactlyInAnyOrder(exam,guide);
        var after = getBody(listing);
        for (String key : List.of("knowledge","material","events","syncReview")) assertThat(after.path(key)).isEqualTo(history.path(key));
        assertThat(after.path("libraryMaterialId").asText()).isEqualTo(main);
        assertThat(getBody(listing+"/sync-versions")).isEqualTo(versions);
        assertThat(getBody(merged).path("material").path("mergedIntoId").asText()).isEqualTo(main);
        mvc.perform(get(merged+"/original").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().bytes(bytes));
        expectConflict(merged+"/drafts",examSettings);
        var reuse = postBody(canonical+"/drafts",Map.of("typeCode","8-2","knowledgeClass","08","useAi",false,"reuseExisting",true));
        assertThat(reuse.path("id").asText()).isEqualTo(exam);
    }

    @Test
    void batchArchivesEachAvailableOriginalAndReportsConflicts() throws Exception {
        var ids = new ArrayList<String>();
        for (String name : List.of("unneeded", "edited", "processing")) {
            ids.add(body(mvc.perform(multipart("/api/materials/upload")
                    .file(new MockMultipartFile("file",name+".txt","text/plain",("batch archive "+name).getBytes(StandardCharsets.UTF_8)))
                    .param("title","批量归档测试 "+name).with(user("collector").roles("ADMIN")).with(csrf())))
                    .path("materialId").asText());
        }
        store.db().sql("UPDATE mc_material SET revision=2 WHERE id=:id").param("id",ids.get(1)).update();
        store.db().sql("""
                INSERT INTO mc_parse_attempt(id,material_id,type_code,state,started_at)
                VALUES ('batch-archive-in-flight',:id,'8-1','RUNNING',:now)
                """).param("id",ids.get(2)).param("now",store.now()).update();
        String endpoint = "/api/materials/batch-archive";
        var payload = Map.of("reason","批量移出无关原文", "items",ids.stream().map(id -> Map.of("id",id,"revision",1)).toList());
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        var outcome = adminPost(endpoint,payload);
        assertThat(outcome).hasSize(3);
        assertThat(outcome.get(0).path("archived").asBoolean()).isTrue();
        assertThat(outcome.get(1).path("message").asText()).contains("已变更");
        assertThat(outcome.get(2).path("message").asText()).contains("正在解析");
        String archived = "/api/materials/"+ids.getFirst();
        assertThat(getBody("/api/materials?query=批量归档测试").path("rows").findValuesAsText("id"))
                .containsExactlyInAnyOrder(ids.get(1),ids.get(2));
        assertThat(getBody(archived).path("material").path("archiveReason").asText()).isEqualTo("批量移出无关原文");
        mvc.perform(get(archived+"/original").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().bytes("batch archive unneeded".getBytes(StandardCharsets.UTF_8)));
        assertThat(adminPost(endpoint,payload).get(0).path("archived").asBoolean()).isTrue();
        assertThat(getBody(archived).path("events").findValuesAsText("action")).containsExactly("ARCHIVED","CAPTURED");
    }

    @Test
    void synchronizesReferenceDataAndVerifiesBusinessSelections() throws Exception {
        mvc.perform(post("/api/business-catalog/refresh").with(user("reader").roles("REVIEWER")).with(csrf()))
                .andExpect(status().isForbidden());
        var state=adminPost("/api/business-catalog/refresh",Map.of());
        assertThat(state.path("specialties").asInt()).isEqualTo(2);
        assertThat(state.path("diseases").asInt()).isEqualTo(2);
        var nodes=getBody("/api/classifications");
        assertThat(nodes.findValuesAsText("remoteKey")).contains("SUBJECT:1701","SUBJECT:170103","DOMAIN:31");
        assertThat(getBody("/api/categories/1/classes").findValuesAsText("code")).contains("01").doesNotContain("17");
        var stable=store.db().sql("SELECT id FROM mc_classification WHERE remote_key='SUBJECT:170103'").query(String.class).single();
        assertThat(stable).isEqualTo("subject-hypertension");
        adminPost("/api/business-catalog/refresh",Map.of());
        assertThat(store.db().sql("SELECT revision FROM mc_classification WHERE id=:id").param("id",stable)
                .query(Integer.class).single()).isEqualTo(2);
        referenceFailure=true;
        try {
            mvc.perform(post("/api/business-catalog/refresh").with(user("collector").roles("ADMIN")).with(csrf()))
                    .andExpect(status().isBadGateway());
            assertThat(getBody("/api/business-catalog").path("diseases").asInt()).isEqualTo(2);
        } finally {referenceFailure=false;}
        var options=getBody("/api/business-catalog/relations/1/icd10Ids?query=Test");
        assertThat(options.path("rows").get(0).path("value").asText()).isEqualTo("fixture-icd");
        assertThat(getBody("/api/business-catalog/parameters/YES_NOT_DICT").get(0).path("value").asText()).isEqualTo("1");
        var added=body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file","relation.txt","text/plain",
                "Dictionary verification".getBytes(StandardCharsets.UTF_8))).with(user("collector").roles("ADMIN")).with(csrf())));
        String source=added.path("materialId").asText();
        postBody("/api/materials/"+source+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract","Reviewed source"));
        var draft=postBody("/api/materials/"+source+"/drafts",Map.of("typeCode","1","useAi",false));
        String path="/api/knowledge/"+draft.path("id").asText();
        for (String rel:List.of("missing-icd","fixture-icd")) {
            var payload=Map.of("revision",1,"title","Test","summary","Reviewed","fields",Map.of("heredity","1"),
                    "relations",Map.of("icd10Ids",List.of(rel)));
            var req=put(path).with(user("reviewer").roles("REVIEWER")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(payload));
            if(rel.startsWith("missing")) mvc.perform(req).andExpect(status().isBadRequest());
            else assertThat(body(mvc.perform(req)).path("relations").path("icd10Ids").get(0).asText()).isEqualTo(rel);
        }
    }

    @Test
    void collectsBusinessLiteratureThroughTheNormalRunAndKeepsReviewPending() throws Exception {
        var detail=getBody("/api/business-literature/"+LIBRARY_ARTICLE);
        assertThat(detail.path("summary").asText()).isEqualTo("Source abstract");
        assertThat(detail.path("attachments").get(0).path("name").asText()).isEqualTo("journal.txt");
        var request="/api/business-literature/"+LIBRARY_ARTICLE+"/collect";
        mvc.perform(post(request).contentType(MediaType.APPLICATION_JSON).content("{\"attachmentId\":\"wrong\"}")
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isBadRequest());
        for(int attempt=0;attempt<2;attempt++) {
            var run=adminPost(request,Map.of("attachmentId","journal-file"));
            var finished=await("/api/runs/"+run.path("id").asText(),"run","SUCCEEDED");
            assertThat(finished.path(attempt==0?"newCount":"duplicateCount").asInt()).isOne();
            var result=getBody("/api/runs/"+run.path("id").asText()).path("results").get(0);
            var material=store.material(result.path("materialId").asText());
            assertThat(material.externalRef()).startsWith("CDSS:31:"+LIBRARY_ARTICLE+":170103");
            assertThat(material.status()).isEqualTo(Records.MaterialStatus.PENDING);
            assertThat(Files.readString(store.verifiedOriginal(material))).isEqualTo("Native literature");
        }
    }

    private JsonNode adminPost(String endpoint, Object payload) throws Exception {
        var request = post(endpoint).with(user("collector").roles("ADMIN")).with(csrf());
        if (payload != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload));
        return body(mvc.perform(request));
    }

    private Path storedPath(String materialId) {
        return originals.resolve(store.db().sql("SELECT original_path FROM mc_original WHERE material_id = :id")
                .param("id", materialId).query(String.class).single());
    }

    private JsonNode await(String endpoint, String key, String state) throws Exception {
        long expires = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        JsonNode current;
        do {
            current = getBody(endpoint).path(key);
            if (state.equals(current.path("status").asText())) return current;
            Thread.sleep(60);
        } while (System.nanoTime() < expires);
        throw new AssertionError("Expected status " + state + ", received " + current);
    }

    private JsonNode postBody(String endpoint, Object payload) throws Exception {
        return body(mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())));
    }

    private JsonNode putBody(String endpoint, Object payload) throws Exception {
        return body(mvc.perform(put(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())));
    }

    private JsonNode getBody(String endpoint) throws Exception {
        return body(mvc.perform(get(endpoint).with(user("reviewer").roles("REVIEWER"))));
    }

    private JsonNode body(ResultActions action) throws Exception {
        return json.readTree(action.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private byte[] pdf() throws IOException {
        return pdf("PDF raw test sentence");
    }

    private byte[] pdf(String sentence) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (var text = new PDPageContentStream(document, page)) {
                text.beginText();
                text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                text.newLineAtOffset(35, 730);
                text.showText(sentence);
                text.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    @Test
    void separatesEvidenceAndMedicalTextAndBlocksARemovedBusinessClass() throws Exception {
        String sourceUrl = "https://example.org/provenance-manual";
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file","manual.txt",
                "text/plain","Clinical text".getBytes(StandardCharsets.UTF_8))).param("title","示例项目")
                .param("sourceUrl",sourceUrl).param("sourceName","医院甲").with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/"+upload.path("materialId").asText();
        fixtureAuthority(upload.path("materialId").asText());
        String citation = "补充出处：乙市人民医院《实验室资料》 https://example.org/original";
        postBody(material+"/decision", Map.of("revision",1,"approved",true,"sourceAbstract","医院甲《示例项目》记载，限指定方法。\n\n"+citation));
        var draft = postBody(material+"/drafts",Map.of("typeCode","8-1","knowledgeClass","08","useAi",false));
        assertThat(draft.path("summary").asText()).isEqualTo("限指定方法。");
        assertThat(draft.path("fields").path("laiyuan").asText()).contains("《示例项目》",citation);
        String endpoint = "/api/knowledge/"+draft.path("id").asText();
        var editFields = new LinkedHashMap<String, String>();
        editFields.put("sampleGather", "血清标本，按原件规定采集、保存和送检");
        editFields.put("clinicalMean", "结果用于辅助临床评估，应结合症状、病史及其他检查综合解释，不单独作为诊断依据。");
        editFields.put("laiyuan", draft.path("fields").path("laiyuan").asText());
        String medicalSummary = "本检验用于评估指定检测对象，结果应结合临床表现和其他检查综合判断。标本类型、采集要求、检测方法及适用限制应以经审核的实验室资料为准，不能仅凭单项结果作出诊断，具体报告解释应遵循对应实验室的规范。";
        draft = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title", draft.path("title").asText(),
                "summary", medicalSummary, "fields", editFields, "relations", Map.of(), "knowledgeClass", "08"));
        var k = store.knowledge(draft.path("id").asText());
        var cdssContent = json.readTree(business.createForm(k,store.material(k.materialId()),workflow.schema(k)).get("content")).path("content");
        String businessCitation = cdssContent.path("laiyuan").asText();
        assertThat(businessCitation).contains("《示例项目》", "乙市人民医院").doesNotContain(sourceUrl, "example.org");
        assertThat(businessCitation.split("示例项目", -1)).hasSize(2);
        assertThat(cdssContent.path("summary").asText()).contains("本检验").doesNotContain("医院","https://","example.org");
        assertThat(getBody("/api/materials?query=示例项目&parseState=COMPLETED").path("rows").get(0).path("generatedTypes").toString()).contains("8-1");
        var pending=postBody(endpoint+"/submit",Map.of("revision",k.revision()));
        var plan=postBody(endpoint+"/sync-review",Map.of("revision",pending.path("revision").asInt()));
        assertThat(getBody("/api/knowledge?query=示例项目&submission=SUBMITTED&publication=UNPUBLISHED").path("total").asInt()).isOne();
        referenceFailure=true;
        try {
            expectConflict(endpoint+"/decision",Map.of("revision",currentRevision(endpoint),"approved",true,"reviewId",plan.path("id").asText()));
        } finally {
            referenceFailure=false;
            body(mvc.perform(post("/api/settings/cdss-test")
                    .with(user("collector").roles("ADMIN")).with(csrf())));
        }
    }

    @Test
    void blocksIncompleteInspectionManualBeforeSubmission() throws Exception {
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "inspection.txt",
                "text/plain", "检查原件内容".getBytes(StandardCharsets.UTF_8))).param("title", "示例影像检查")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + upload.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "原件说明待补充"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "8-2", "knowledgeClass", "08", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        mvc.perform(post(endpoint + "/submit").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", draft.path("revision").asInt())))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        String completeSummary = "本示例检查用于说明所评估的身体部位及其辅助临床诊断用途，结果需结合病史、症状和其他检查综合判断。检查前准备、影像采集方法和风险提示以本次审核的原始说明书为依据，不能仅凭影像结果独立作出诊断。";
        draft = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title", draft.path("title").asText(),
                "summary", completeSummary,
                "fields", Map.of("clinicalMean", completeSummary,
                        "examMethod", "按照原件规定使用影像设备采集检查部位影像并按规范出具报告。"),
                "relations", Map.of(), "knowledgeClass", "08"));
        mvc.perform(post(endpoint + "/submit").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", draft.path("revision").asInt())))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        draft = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(), "title", draft.path("title").asText(),
                "summary", completeSummary,
                "fields", Map.of("clinicalMean", "本示例检查结果可为相关疾病的临床评估提供影像学参考，须结合患者病史和其他检查综合解释。",
                        "examMethod", "按照原件规定使用影像设备采集检查部位影像并按规范出具报告。"),
                "relations", Map.of(), "knowledgeClass", "08"));
        var pending = postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));
        assertThat(pending.path("status").asText()).isEqualTo("PENDING");

        // A pending draft saved before the quality checks may still contain an incomplete summary.
        store.db().sql("UPDATE mc_knowledge SET summary=:summary WHERE id=:id")
                .param("summary", "历史短摘要").param("id", draft.path("id").asText()).update();
        var review = postBody(endpoint + "/sync-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(review.path("qualityIssues").toString()).contains("医学摘要少于 80");
        assertThat(getBody(endpoint).path("syncReview").path("qualityIssues")).isEqualTo(review.path("qualityIssues"));
        mvc.perform(post(endpoint + "/decision").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", currentRevision(endpoint), "approved", true,
                        "reviewId", review.path("id").asText(), "acceptSimilar", true)))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        assertThat(getBody(endpoint).path("knowledge").path("status").asText()).isEqualTo("PENDING");
    }

    @Test
    void promptsManualAnalysisForHospitalWideContent() throws Exception {
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "manual.txt",
                "text/plain", "检验项目原件正文".getBytes(StandardCharsets.UTF_8))).param("title", "示例检验项目")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + upload.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "待模型分析的原件资料"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "8-1", "knowledgeClass", "08", "useAi", true));
        assertThat(MODEL_REQUEST.get()).contains("多家医院通用", "不能把单一机构的标本量", "sourceScope")
                .doesNotContain("按本院已验证");
        assertThat(getBody("/api/knowledge/"+draft.path("id").asText()).path("events").findValuesAsText("note"))
                .contains("检验项目原件正文");
    }

    @Test
    void doesNotCreateGenericDraftFromHospitalSpecificManual() throws Exception {
        MODEL_MANUAL_SCOPE.set("LOCAL_ONLY");
        try {
            var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "local-manual.txt",
                    "text/plain", "医院内部检查准备要求".getBytes(StandardCharsets.UTF_8))).param("title", "机构专属检查须知")
                    .with(user("collector").roles("ADMIN")).with(csrf())));
            String material = "/api/materials/" + upload.path("materialId").asText();
            postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "机构内部操作要求"));
            mvc.perform(post(material + "/drafts").contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("typeCode", "8-1", "knowledgeClass", "08", "useAi", true)))
                    .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
            assertThat(getBody(material).path("knowledge").path("total").asInt()).isZero();
        } finally {
            MODEL_MANUAL_SCOPE.set("GENERAL");
        }
    }

    @Test
    void findsSelectedTargetsBeyondTheFirstFortyPdfPages() throws Exception {
        try (var document=new PDDocument(); var out=new ByteArrayOutputStream()) {
            for (int i=0;i<41;i++) document.addPage(new PDPage());
            try (var text=new PDPageContentStream(document,document.getPage(40))) {
                text.beginText(); text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
                text.newLineAtOffset(32,710); text.showText("Target project appears only on the last page."); text.endText();
            }
            document.save(out);
            var reader=new DocumentReader();
            assertThat(reader.pdfForAnalysis(out.toByteArray())).doesNotContain("Target project");
            var scope = new ParseScope("08","检验检查","itemIds",new BusinessCatalog.Option("fixture","Target project","T1",""));
            assertThat(reader.pdfForAnalysis(out.toByteArray(),scope).excerpts()).singleElement().satisfies(excerpt -> {
                assertThat(excerpt.page()).isEqualTo(41);
                assertThat(excerpt.text()).contains("only on the last page");
            });
        }
    }

    @Test
    void scopesPdfCandidatesAndKeepsModelAndRevisionEvidenceSeparate() throws Exception {
        try (var document = new PDDocument(); var out = new ByteArrayOutputStream()) {
            writePdfPage(document, "1.1 HCM", "1.1.1 Diagnosis", "HCM diagnostic fixture.",
                    "1.2 DCM", "1.2.1 Definition", "DCM definition fixture.",
                    "Figure 1 ICD implantation", "An unrelated illustration of device therapy.", "5 year risk value");
            writePdfPage(document, "1.2.2 Clinical diagnosis", "DCM clinical diagnosis fixture.",
                    "1.2.3 Treatment", "DCM device therapy fixture.");
            writePdfPage(document, "Table 3 Exercise recommendations", "HCM", "HCM exercise fixture.",
                    "DCM", "DCM exercise fixture.", "2.1 Other chapter", "An unrelated chapter.");
            document.save(out);
            var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile(
                    "file","focused-fixture.pdf","application/pdf",out.toByteArray()))
                    .with(user("collector").roles("ADMIN")).with(csrf())));
            String material = "/api/materials/"+upload.path("materialId").asText();
            postBody(material+"/decision",Map.of("revision",1,"approved",true));
            for (String classCode : List.of("1001","1005")) {
                String draft = postBody(material+"/drafts",Map.of("typeCode","1","knowledgeClass",classCode,"useAi",true,
                        "target",Map.of("relation","icd10Ids","value","fixture-dcm"))).path("id").asText();
                String endpoint = "/api/knowledge/"+draft;
                JsonNode prompt = json.readTree(json.readTree(MODEL_REQUEST.get()).path("messages").get(1).path("content").asText());
                assertThat(prompt.path("targetCode").asText()).isEqualTo("I42.000");
                assertThat(prompt.path("targetAliases").toString()).contains("\"DCM\"");
                assertThat(prompt.path("knowledgeClass").asText()).isEqualTo(classCode.equals("1001") ? "诊断依据" : "健康教育");
                assertThat(prompt.path("sourcePassages").toString()).doesNotContain("device therapy","HCM diagnostic fixture","HCM exercise fixture");
                var parsed = getBody(endpoint);
                JsonNode modelExcerpts = parsed.path("modelExcerpts");
                assertThat(modelExcerpts.get(0).path("page").asInt()).isEqualTo(classCode.equals("1001") ? 2 : 3);
                assertThat(modelExcerpts.get(0).path("text").asText()).contains(classCode.equals("1001")
                        ? "DCM clinical diagnosis fixture" : "DCM exercise fixture");
                assertThat(parsed.path("revisionEvidence").path("pages")).isEmpty();
                var edit = new LinkedHashMap<String,Object>(Map.of("revision",1,"title","核对后的稿件","summary","核对后的摘要",
                        "fields",Map.of("laiyuan","本原件依据另核 PDF 第 1 页"),"relations",Map.of("icd10Ids",List.of("fixture-dcm"))));
                edit.put("evidencePages",List.of(4));
                mvc.perform(put(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(edit))
                        .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
                edit.put("evidencePages",List.of(1));
                body(mvc.perform(put(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(edit))
                        .with(user("reviewer").roles("REVIEWER")).with(csrf())));
                var reread = getBody(endpoint);
                assertThat(reread.path("modelExcerpts")).isEqualTo(modelExcerpts);
                assertThat(reread.path("revisionEvidence").path("pages").toString()).isEqualTo("[1]");
                assertThat(reread.path("revisionEvidence").path("citation").asText()).contains("PDF 第 1 页");
            }
            assertThat(KnowledgeEvidence.citedPages("出处，第 4.1 节，PDF 第 7–9 页（期刊第 426–428 页）"))
                    .containsExactly(7,8,9);
        }
    }

    private void writePdfPage(PDDocument document, String... lines) throws IOException {
        var page = new PDPage();
        document.addPage(page);
        try (var stream = new PDPageContentStream(document,page)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
            stream.newLineAtOffset(32,710);
            for (String line : lines) {
                stream.showText(line);
                stream.newLineAtOffset(0,-17);
            }
            stream.endText();
        }
    }

    @Test
    void separatesParseTargetsAndRequiresVerbatimEvidenceForTargetedAnalysis() throws Exception {
        String evidence = "该资料覆盖两个不同的检验项目。";
        var file = new MockMultipartFile("file","target.txt","text/plain",evidence.getBytes(StandardCharsets.UTF_8));
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(file).param("title","多目标核对测试")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/"+upload.path("materialId").asText();
        postBody(material+"/decision",Map.of("revision",1,"approved",true));
        var plan = new java.util.HashMap<String,Object>(Map.of("typeCode","8-1","knowledgeClass","08","useAi",false,
                "requestId",java.util.UUID.randomUUID().toString(),"reuseExisting",true,"target",Map.of("relation","itemIds","value","lab-A")));
        var a = postBody(material+"/drafts",plan);
        assertThat(a.path("title").asText()).isEqualTo("项目 A");
        assertThat(a.path("summary").asText("")).isEmpty();
        assertThat(a.path("relations").path("itemIds").get(0).asText()).isEqualTo("lab-A");
        plan.put("target",Map.of("relation","itemIds","value","lab-B"));
        expectConflict(material+"/drafts",plan);
        plan.put("requestId",java.util.UUID.randomUUID().toString());
        plan.put("useAi",true);
        var b = postBody(material+"/drafts",plan);
        assertThat(MODEL_REQUEST.get()).contains("targetName","项目 B");
        assertThat(b.path("id")).isNotEqualTo(a.path("id"));
        plan.put("requestId",java.util.UUID.randomUUID().toString());
        assertThat(postBody(material+"/drafts",plan).path("id")).isEqualTo(b.path("id"));
        assertThat(getBody("/api/knowledge/"+b.path("id").asText()).path("events").findValuesAsText("note")).contains(evidence);
        assertThat(getBody("/api/materials/choices?query=多目标核对测试").path("rows").get(0).size()).isEqualTo(2);
        plan.put("target",Map.of("relation","itemIds","value","inactive"));
        mvc.perform(post(material+"/drafts").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(plan))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        plan.put("target",Map.of("relation","itemIds","value","lab-C"));
        mvc.perform(post(material+"/drafts").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(plan))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        assertThat(getBody(material).path("knowledge").path("total").asInt()).isEqualTo(2);
    }

    @Test
    void locatesTheCurrentResultAcrossSiblingPagesWithoutMixingOriginals() throws Exception {
        var upload=body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file","pages.txt",
                "text/plain","Stable sibling ordering".getBytes(StandardCharsets.UTF_8)))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material="/api/materials/"+upload.path("materialId").asText();
        postBody(material+"/decision",Map.of("revision",1,"approved",true));
        String oldest=postBody(material+"/drafts",Map.of("typeCode","8-1","knowledgeClass","08")).path("id").asText();
        store.db().sql("UPDATE mc_knowledge SET created_at=1 WHERE id=:id").param("id",oldest).update();
        for (int i=0;i<20;i++) postBody(material+"/drafts",Map.of("typeCode","8-1","knowledgeClass","08"));
        var source="/api/knowledge/"+oldest+"/siblings";
        var last=getBody(source);
        assertThat(last.path("total").asInt()).isEqualTo(21);
        assertThat(last.path("page").asInt()).isEqualTo(2);
        assertThat(last.path("rows").get(0).path("id").asText()).isEqualTo(oldest);
        assertThat(getBody(source+"?page=1").path("rows").findValuesAsText("id")).hasSize(20).doesNotContain(oldest);
    }

    @Test
    void separatesReviewWorkAndKeepsOnlyTheCurrentBusinessVersionByDefault() throws Exception {
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "queues.txt",
                "text/plain", "同一业务记录的办理版本。".getBytes(StandardCharsets.UTF_8)))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        var materialId = upload.path("materialId").asText();
        String material = "/api/materials/" + materialId;
        postBody(material + "/decision", Map.of("revision",1,"approved",true));
        String businessId = "work-queue-" + materialId;
        String older = queueRow(material, "SYNCED", businessId, "CREATED", 100);
        String latest = queueRow(material, "SYNCED", businessId, "UPDATED", 200);
        String skipped = queueRow(material, "SYNCED", businessId, "SKIPPED", 300);
        String reference = queueRow(material, "REFERENCE_ONLY", null, null, 400);
        String pending = queueRow(material, "PENDING", null, null, 500);
        String failed = queueRow(material, "SYNC_FAILED", null, null, 600);
        String returned = queueRow(material, "RETURNED", null, null, 700);

        String list = "/api/knowledge?materialId=" + materialId;
        assertThat(getBody(list).path("total").asInt()).isEqualTo(7);
        assertThat(getBody(list + "&queue=REVIEW").path("rows").findValuesAsText("id")).containsExactly(pending);
        assertThat(getBody(list + "&queue=DELIVERY").path("rows").findValuesAsText("id")).containsExactly(failed);
        assertThat(getBody(list + "&queue=EDIT").path("rows").findValuesAsText("id")).containsExactly(returned);
        var records = getBody(list + "&queue=RECORDS&size=2&page=2");
        assertThat(records.path("total").asInt()).isEqualTo(3);
        assertThat(records.path("rows").findValuesAsText("id")).containsExactly(latest);
        assertThat(getBody(list + "&queue=RECORDS").path("rows").findValuesAsText("id")).containsExactly(reference,skipped,latest);
        assertThat(getBody(list + "&queue=RECORDS&includeHistory=true").path("rows").findValuesAsText("id"))
                .containsExactly(reference,skipped,latest,older);
        assertThat(getBody(list + "&queue=RECORDS&sync=SYNCED").path("rows").findValuesAsText("id")).containsExactly(latest);
    }

    private String queueRow(String material, String status, String remote, String phase, long date) throws Exception {
        String id = postBody(material + "/drafts",Map.of("typeCode","31","knowledgeClass","17")).path("id").asText();
        store.db().sql("UPDATE mc_knowledge SET status=:status,updated_at=:date,remote_id=:remote,sync_phase=:phase WHERE id=:id")
                .param("status",status).param("date",date).param("remote",remote,java.sql.Types.VARCHAR)
                .param("phase",phase,java.sql.Types.VARCHAR).param("id",id).update();
        return id;
    }

    @Test
    void generatesEnglishPdfKnowledgeInTheConfiguredLanguageWithoutReplacingEarlierDrafts() throws Exception {
        String settings = "/api/settings/collection";
        mvc.perform(get(settings).with(user("collector").roles("ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.translateToChinese").value(true));
        mvc.perform(put(settings).contentType(MediaType.APPLICATION_JSON).content("{\"translateToChinese\":false}")
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());

        String source = "Foreign output fixture. The document compares 2 image orientations.";
        byte[] pdf = pdf(source);
        var upload = body(mvc.perform(multipart("/api/materials/upload")
                .file(new MockMultipartFile("file","language-fixture.pdf","application/pdf",pdf))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/"+upload.path("materialId").asText();
        postBody(material+"/decision",Map.of("revision",1,"approved",true));
        var request = Map.of("typeCode","31","knowledgeClass","17","useAi",true,"reuseExisting",true);
        var firstId = java.util.UUID.randomUUID().toString();
        var queued = new java.util.HashMap<>(request);
        queued.put("requestId",firstId);
        enqueue(material+"/parse-jobs",Map.of("entries",List.of(Map.of("draft",queued,"label","PDF 语言测试"))));
        assertThat(awaitParse(material+"/parse-jobs",firstId,"COMPLETED").path("parseLanguage").asText()).isEqualTo("CHINESE");
        var first = getBody("/api/knowledge/"+firstId);
        assertThat(first.path("knowledge").path("title").asText()).isEqualTo("影像方向比较");
        assertThat(first.path("knowledge").path("summary").asText()).isEqualTo("文档比较了两种影像方向。");
        assertThat(first.path("modelExcerpts").get(0).path("text").asText()).contains(source);

        try {
            assertThat(setTranslation(false).path("translateToChinese").asBoolean()).isFalse();
            var second = postBody(material+"/drafts", request);
            assertThat(second.path("id").asText()).isNotEqualTo(firstId);
            assertThat(second.path("parseLanguage").asText()).isEqualTo("SOURCE");
            assertThat(second.path("title").asText()).isEqualTo("Image orientation comparison");
            assertThat(second.path("summary").asText()).isEqualTo("The document compares 2 image orientations.");
            assertThat(postBody(material+"/drafts", request).path("id")).isEqualTo(second.path("id"));
            var secondDetail = getBody("/api/knowledge/"+second.path("id").asText());
            assertThat(secondDetail.path("modelExcerpts")).isEqualTo(first.path("modelExcerpts"));
            assertThat(getBody("/api/knowledge/"+firstId).path("knowledge")).isEqualTo(first.path("knowledge"));
            mvc.perform(get(material+"/original").with(user("reviewer").roles("REVIEWER")))
                    .andExpect(status().isOk()).andExpect(content().bytes(pdf));
        } finally {
            setTranslation(true);
        }
        assertThat(postBody(material+"/drafts",request).path("id").asText()).isEqualTo(firstId);
    }

    private JsonNode setTranslation(boolean enabled) throws Exception {
        return body(mvc.perform(put("/api/settings/collection").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("translateToChinese",enabled)))
                .with(user("collector").roles("ADMIN")).with(csrf())));
    }

    @Test
    void savesParseQueueAndRetriesOnlyTheFailedTarget() throws Exception {
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "queued.txt",
                "text/plain", "独立核对两项解析结果和原文证据。".getBytes(StandardCharsets.UTF_8)))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + upload.path("materialId").asText();
        String url = material + "/parse-jobs";
        String first = java.util.UUID.randomUUID().toString();
        String second = java.util.UUID.randomUUID().toString();
        var batch = Map.of("entries", List.of(parseEntry(first,"lab-B"),parseEntry(second,"lab-C")));
        expectConflict(url, batch);
        var verified = postBody(material + "/decision", Map.of("revision", 1, "approved", true, "title", "已核对的原文题名"));
        assertThat(verified.path("displayFileName").asText()).isEqualTo("已核对的原文题名.txt");
        enqueue(url,batch);
        JsonNode done = awaitParse(url, first, "COMPLETED");
        assertThat(done.path("resultId").asText()).isEqualTo(first);
        JsonNode failed = awaitParse(url, second, "FAILED");
        assertThat(failed.path("error").asText()).contains("原文依据");
        assertThat(getBody(material).path("parseState").asText()).isEqualTo("FAILED");
        enqueue(url,batch);
        assertThat(awaitParse(url, second, "FAILED").path("error")).isEqualTo(failed.path("error"));
        expectConflict(url + "/" + first + "/retry", Map.of());
        try {
            setTranslation(false);
            allowTargetC = true;
            enqueue(url + "/" + second + "/retry", Map.of());
            var retried = awaitParse(url, second, "COMPLETED");
            assertThat(retried.path("resultId").asText()).isEqualTo(second);
            assertThat(retried.path("parseLanguage").asText()).isEqualTo("CHINESE");
            assertThat(getBody("/api/knowledge/" + second).path("knowledge").path("parseLanguage").asText()).isEqualTo("CHINESE");
            assertThat(getBody(material).path("parseState").asText()).isEqualTo("COMPLETED");
            assertThat(getBody(material).path("knowledge").path("total").asInt()).isEqualTo(2);
            assertThat(getBody("/api/knowledge/" + second).path("events").findValuesAsText("note"))
                    .contains("独立核对两项解析结果和原文证据。");
        } finally {
            allowTargetC = false;
            setTranslation(true);
        }
    }

    @Test
    void letsAnInterruptedParseUseTheSameRequestAndDoesNotUnblockSync() throws Exception {
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file", "interrupted.txt",
                "text/plain", "待恢复的解析对象。".getBytes(StandardCharsets.UTF_8)))
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String materialId = upload.path("materialId").asText();
        String material = "/api/materials/" + materialId;
        postBody(material + "/decision", Map.of("revision",1,"approved",true));
        String request = java.util.UUID.randomUUID().toString();
        long old = store.now() - MaterialService.PARSE_TIMEOUT - 1000;
        store.db().sql("""
                INSERT INTO mc_parse_attempt(id,material_id,state,started_at,queued_at,actor,
                  type_code,class_code,parse_target_key,request_json)
                VALUES(:id,:material,'RUNNING',:old,:old,'reviewer','8-1','08','itemIds:lab-B',:entry)
                """).param("id",request).param("material",materialId).param("old",old)
                .param("entry",json.writeValueAsString(parseEntry(request,"lab-B")),java.sql.Types.CLOB).update();
        String url = material + "/parse-jobs";
        assertThat(awaitParse(url,request,"FAILED").path("error").asText()).contains("中断或超时");
        enqueue(url + "/" + request + "/retry",Map.of());
        JsonNode completed = awaitParse(url,request,"COMPLETED");
        assertThat(completed.path("resultId").asText()).isEqualTo(request);
        String draft = "/api/knowledge/" + request;
        assertThat(getBody(draft).path("knowledge").path("status").asText()).isEqualTo("DRAFT");
        expectConflict(draft + "/sync",Map.of("revision",1));
    }

    private Map<String, Object> parseEntry(String request, String target) {
        return Map.of("label",target,"draft",Map.of("typeCode","8-1","knowledgeClass","08","useAi",true,
                "requestId",request,"reuseExisting",true,"target",Map.of("relation","itemIds","value",target)));
    }

    private void enqueue(String endpoint, Object payload) throws Exception {
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isAccepted());
    }

    private JsonNode awaitParse(String endpoint, String id, String state) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        JsonNode progress;
        do {
            progress = getBody(endpoint);
            for (var job : progress.path("jobs")) {
                if (id.equals(job.path("id").asText()) && state.equals(job.path("state").asText())) return job;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected " + state + " for " + id + ", received " + progress);
    }

    @Test
    void persistsParseResultsAndReusesTheSelectedTemplateAcrossSessions() throws Exception {
        var upload = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file","parse.txt",
                "text/plain","Reusable original".getBytes(StandardCharsets.UTF_8))).param("title","模板复用测试")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String id = upload.path("materialId").asText();
        String material = "/api/materials/"+id;
        postBody(material+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract","等待模板解析的资料。"));
        var request = Map.of("typeCode","8-1","knowledgeClass","08","useAi",false,"reuseExisting",true);
        store.db().sql("""
                INSERT INTO mc_parse_attempt(id,material_id,type_code,class_code,state,started_at)
                VALUES ('parse-in-flight',:id,'8-1','08','RUNNING',:now)
                """).param("id",id).param("now",store.now()).update();
        assertThat(getBody(material).path("parseState").asText()).isEqualTo("RUNNING");
        expectConflict(material+"/drafts",request);
        store.db().sql("UPDATE mc_parse_attempt SET state='FAILED',finished_at=:now WHERE id='parse-in-flight'")
                .param("now",store.now()).update();
        assertThat(getBody(material).path("parseState").asText()).isEqualTo("FAILED");
        var result = postBody(material+"/drafts",request);
        assertThat(getBody(material).path("parseState").asText()).isEqualTo("COMPLETED");
        var repeated = postBody(material+"/drafts",Map.of("typeCode","8-1","knowledgeClass","08","useAi",true,
                "reuseExisting",true,"requestId",java.util.UUID.randomUUID().toString()));
        assertThat(repeated).isEqualTo(result);
        assertThat(getBody(material).path("knowledge").path("total").asInt()).isOne();
        assertThat(store.db().sql("SELECT COUNT(*) FROM mc_parse_attempt WHERE material_id=:id").param("id",id)
                .query(Integer.class).single()).isEqualTo(2);
        var another = postBody(material+"/drafts",Map.of("typeCode","31","knowledgeClass","17","useAi",false,"reuseExisting",true));
        assertThat(another.path("id")).isNotEqualTo(result.path("id"));
        assertThat(getBody(material).path("knowledge").path("total").asInt()).isEqualTo(2);
    }

    @Test
    void removesASyncedOriginalFromActiveViewsWhilePreservingItsReceipt() throws Exception {
        String remote = "archived-fixture-article";
        String originalId = createThroughCollector(remote,"31","17");
        String original = "/api/knowledge/"+originalId;
        String materialId = getBody(original).path("material").path("id").asText();
        String material = "/api/materials/"+materialId;
        var revision = postBody(original+"/revisions",Map.of("revision",currentRevision(original)));
        String draft = "/api/knowledge/"+revision.path("id").asText();
        mvc.perform(put(draft).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "revision",revision.path("revision").asInt(),"title","可核对的中文文献题名","summary","已保存的摘要。")))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isOk());
        var before = getBody(material);
        assertThat(before.path("removal").path("purge").asBoolean()).isFalse();
        assertThat(before.path("material").path("displayFileName").asText()).isEqualTo("可核对的中文文献题名.txt");
        var p = json.writeValueAsBytes(Map.of("revision",before.path("material").path("revision").asInt(),"reason","移除测试资料"));
        mvc.perform(post(material+"/archive").contentType(MediaType.APPLICATION_JSON).content(p)
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isForbidden());
        var nativeBefore = Map.copyOf(BUSINESS_RECORDS.get(remote));
        mvc.perform(post(material+"/archive").contentType(MediaType.APPLICATION_JSON).content(p)
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        var archived = getBody(material);
        assertThat(archived.path("material").path("archiveReason").asText()).isEqualTo("移除测试资料");
        assertThat(archived.path("knowledge").path("total").asInt()).isEqualTo(2);
        assertThat(getBody("/api/materials?query=collector-seed-"+remote).path("total").asInt()).isZero();
        assertThat(getBody("/api/knowledge?materialId="+materialId).path("total").asInt()).isZero();
        assertThat(getBody(original).path("canRevise").asBoolean()).isFalse();
        var file = mvc.perform(get(material+"/original").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(org.springframework.http.ContentDisposition.parse(file.getHeader("Content-Disposition")).getFilename())
                .isEqualTo("可核对的中文文献题名.txt");
        assertThat(getBody(original+"/business-records/"+remote).path("record").path("id").asText()).isEqualTo(remote);
        expectConflict(material+"/drafts",Map.of("typeCode","31","knowledgeClass","17","useAi",false));
        expectConflict(draft+"/submit",Map.of("revision",currentRevision(draft)));
        expectConflict(original+"/revisions",Map.of("revision",currentRevision(original)));
        assertThat(BUSINESS_RECORDS.get(remote)).isEqualTo(nativeBefore);
    }

    @Test
    void showsRelatedBusinessMaterialAndRecordsAnExplicitSyncChoice() throws Exception {
        String title = "示例高血压用药评估指南2025版";
        String remote = "related-published-guide";
        var old = businessRecord(remote,"示例高血压用药评估指南2024版","https://example.org/guide-2024");
        old.put("releaseStatus","1");
        old.put("source","参考来源");
        BUSINESS_RECORDS.put(remote,old);
        var uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                "original.txt","text/plain","Fictional guide".getBytes(StandardCharsets.UTF_8))).param("title",title)
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/"+uploaded.path("materialId").asText();
        fixtureAuthority(uploaded.path("materialId").asText());
        postBody(material+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract","示例摘要。"));
        var draft = postBody(material+"/drafts",Map.of("typeCode","31","knowledgeClass","17","useAi",false));
        String path = "/api/knowledge/"+draft.path("id").asText();
        postBody(path+"/submit",Map.of("revision",draft.path("revision").asInt()));
        var preview = postBody(path+"/sync-review",Map.of("revision",currentRevision(path)));
        assertThat(preview.path("operation").asText()).isEqualTo("CREATE");
        assertThat(preview.path("similarityChecked").asBoolean()).isTrue();
        assertThat(preview.path("related").findValuesAsText("id")).contains(remote);
        var reference = getBody(path+"/business-records/"+remote);
        assertThat(reference.path("summary").asText()).isEqualTo("Old reviewed abstract");
        assertThat(reference.path("category").asText()).contains("期刊");
        assertThat(reference.path("enabled").asText()).isEqualTo("1");
        assertThat(reference.path("publication").asText()).isEqualTo("1");
        expectConflict(path+"/decision",Map.of("revision",currentRevision(path),"approved",true,"reviewId",preview.path("id").asText()));
        var declined = postBody(path+"/sync-decline",Map.of("revision",currentRevision(path),
                "reviewId",preview.path("id").asText(),"note","沿用现有业务资料"));
        assertThat(declined.path("status").asText()).isEqualTo("SYNC_DECLINED");
        assertThat(getBody(path).path("syncReview").path("related").findValuesAsText("id")).contains(remote);
        expectConflict(path+"/sync",Map.of("revision",currentRevision(path)));
        var comparedAgain = postBody(path+"/sync-review",Map.of("revision",currentRevision(path)));
        var approved = postBody(path+"/decision",Map.of("revision",currentRevision(path),"approved",true,
                "reviewId",comparedAgain.path("id").asText(),"acceptSimilar",true));
        assertThat(approved.path("status").asText()).isEqualTo("APPROVED");
        assertThat(BUSINESS_RECORDS.get(remote)).isEqualTo(old);
    }

    @Test
    void retriesShortLivedSourceOutages() throws Exception {
        SOURCE_ATTEMPTS.set(0);
        assertThat(sourceHttp.get(base() + "/source-transient").bytes()).isNotEmpty();
        assertThat(SOURCE_ATTEMPTS.get()).isEqualTo(2);
        assertThat(SourceHttp.retryDelay("120")).isEqualTo(120_000);
        assertThat(SourceHttp.retryDelay("invalid")).isNegative();
    }

    @Test
    void matchesLegacyManualByAliasWithinSubtypeAndPreservesQualifiers() throws Exception {
        var uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                "lab-alias.txt", "text/plain", "项目说明及资料".getBytes(StandardCharsets.UTF_8)))
                .param("sourceUrl", "https://example.org/manual-alias").param("title", "血清谷草转氨酶测定")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = uploaded.path("materialId").asText();
        postBody("/api/materials/"+material+"/decision",Map.of("revision",1,"approved",true,"sourceAbstract","项目摘要"));
        var draft = postBody("/api/materials/"+material+"/drafts",Map.of("typeCode","8-1","knowledgeClass","08","useAi",false));
        String endpoint = "/api/knowledge/"+draft.path("id").asText();
        mvc.perform(post(endpoint+"/submit").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision",draft.path("revision").asInt())))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isBadRequest());
        draft = putBody(endpoint, Map.of("revision",draft.path("revision").asInt(), "title", draft.path("title").asText(),
                "summary", "本检验用于测定血清谷草转氨酶相关指标并辅助临床评估。结果应结合患者症状、病史及其他检查综合判断，具体标本类型、检测方法和参考范围以原件与实验室报告为准，不能脱离临床背景单独解释。",
                "fields", Map.of("sampleGather", "血清标本，按实验室要求采集和保存",
                        "clinicalMean", "检测结果用于辅助临床评估，应与症状、病史及其他检查结果综合解释，不单独作为诊断依据。"),
                "relations", Map.of(), "knowledgeClass", "08"));
        for (String id : List.of("alias-legacy","alias-wrong-subtype","alias-plasma")) {
            String name = (id.equals("alias-plasma") ? "血浆" : "血清")+"天冬氨酸氨基转移酶检测";
            var original = businessRecord(id, name, "https://example.org/earlier-lab");
            original.put("type","8");
            original.put("childType",id.equals("alias-wrong-subtype") ? "8-2" : "8-1");
            original.remove("knowledgeClass");
            BUSINESS_RECORDS.put(id,original);
            BUSINESS_AFFIXES.put(id,List.of());
        }
        postBody(endpoint+"/submit",Map.of("revision",draft.path("revision").asInt()));
        var review = postBody(endpoint+"/sync-review",Map.of("revision",currentRevision(endpoint)));
        assertThat(review.path("operation").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(review.path("candidates")).hasSize(1);
        assertThat(review.path("target").path("id").asText()).isEqualTo("alias-legacy");
        assertThat(review.path("differences").findValuesAsText("field")).doesNotContain("标题");
        assertThat(getBody(endpoint).path("knowledge").path("status").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(getBody("/api/knowledge?human=PENDING&query=血清谷草转氨酶").path("total").asInt()).isZero();
        assertThat(getBody("/api/knowledge?sync=REFERENCE_ONLY&query=血清谷草转氨酶").path("total").asInt()).isOne();
        store.db().sql("UPDATE mc_knowledge SET knowledge_class=NULL WHERE id=:id").param("id",draft.path("id").asText()).update();
        var historical = postBody(endpoint+"/sync-review",Map.of("revision",currentRevision(endpoint)));
        assertThat(historical.path("operation").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(historical.path("target").path("id").asText()).isEqualTo("alias-legacy");
        assertThat(historical.path("differences").findValuesAsText("field")).contains("业务类别");
        int revision = currentRevision(endpoint);
        expectConflict(endpoint+"/sync-review",Map.of("revision",revision,"targetId","alias-plasma","manual",true));
        expectConflict(endpoint+"/decision",Map.of("revision",revision,"approved",true,"reviewId",historical.path("id").asText()));
        expectConflict(endpoint+"/sync",Map.of("revision",revision));
    }

    @Test
    void reopensReferenceOnlyAndDeclinedDraftsForEditing() throws Exception {
        String remote = "reopen-native-disease";
        var existing = businessRecord(remote, "重开测试高血压诊疗规范2024版", "https://example.org/reopen-native");
        existing.put("type", "1");
        existing.put("knowledgeClass", "01");
        BUSINESS_RECORDS.put(remote, existing);

        var uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                "reopen.txt", "text/plain", "高血压诊断和治疗参考原文。".getBytes(StandardCharsets.UTF_8)))
                .param("title", "重开测试高血压诊疗规范2024版")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String material = "/api/materials/" + uploaded.path("materialId").asText();
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "初始摘要内容。"));
        var draft = postBody(material + "/drafts", Map.of("typeCode", "1", "knowledgeClass", "01", "useAi", false));
        String endpoint = "/api/knowledge/" + draft.path("id").asText();
        postBody(endpoint + "/submit", Map.of("revision", draft.path("revision").asInt()));

        var refReview = postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint)));
        assertThat(refReview.path("operation").asText()).isEqualTo("REFERENCE_ONLY");
        assertThat(getBody(endpoint).path("knowledge").path("status").asText()).isEqualTo("REFERENCE_ONLY");

        var reopenedFromRef = postBody(endpoint + "/reopen", Map.of("revision", currentRevision(endpoint), "note", "需补充专题限定词后重审"));
        assertThat(reopenedFromRef.path("status").asText()).isEqualTo("RETURNED");
        var afterRefReopen = getBody(endpoint);
        assertThat(afterRefReopen.path("syncReview").isMissingNode() || afterRefReopen.path("syncReview").isNull()).isTrue();

        var edited = putBody(endpoint, Map.of("revision", reopenedFromRef.path("revision").asInt(),
                "title", "重开测试高血压诊疗规范2025版", "summary", "修订后的2025版高血压专题摘要。",
                "fields", Map.of(), "relations", Map.of(), "knowledgeClass", "01"));
        postBody(endpoint + "/submit", Map.of("revision", edited.path("revision").asInt()));
        var nextReview = postBody(endpoint + "/sync-review", Map.of("revision", currentRevision(endpoint)));
        assertThat(nextReview.path("operation").asText()).isEqualTo("CREATE");
        assertThat(nextReview.path("related").findValuesAsText("id")).contains(remote);

        var declined = postBody(endpoint + "/sync-decline", Map.of("revision", currentRevision(endpoint),
                "reviewId", nextReview.path("id").asText(), "note", "暂不入库"));
        assertThat(declined.path("status").asText()).isEqualTo("SYNC_DECLINED");

        var reopenedFromDeclined = postBody(endpoint + "/reopen", Map.of("revision", currentRevision(endpoint), "note", "补充证据后重新提交"));
        assertThat(reopenedFromDeclined.path("status").asText()).isEqualTo("RETURNED");
        var afterDeclineReopen = getBody(endpoint);
        assertThat(afterDeclineReopen.path("syncReview").isMissingNode() || afterDeclineReopen.path("syncReview").isNull()).isTrue();
    }

    @Test
    void excludesArchivedMaterialsFromTaskSubjectScope() throws Exception {
        var subject = adminPost("/api/classifications", Map.of("groupCode", "SUBJECT",
                "name", "归档过滤测试学科-" + java.util.UUID.randomUUID(), "displayOrder", 99, "enabled", true));
        String subjectId = subject.path("id").asText();
        var task = adminPost("/api/tasks", Map.of("name", "归档过滤测试任务", "mode", "UPLOAD",
                "enabled", true, "captureMode", "SINGLE", "resultLimit", 1, "intervalMinutes", 0, "scheduleMode", "MANUAL"));
        String taskId = task.path("id").asText();
        var uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                "scope-archive.txt", "text/plain", "归档过滤测试原文内容。".getBytes(StandardCharsets.UTF_8)))
                .param("taskId", taskId).with(user("collector").roles("ADMIN")).with(csrf())));
        String materialId = uploaded.path("materialId").asText();
        mvc.perform(put("/api/materials/classifications").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("groupCode", "SUBJECT", "materialIds", List.of(materialId), "classIds", List.of(subjectId))))
                .with(user("reviewer").roles("REVIEWER")).with(csrf())).andExpect(status().isOk());

        assertThat(getBody("/api/tasks?subjectId=" + subjectId).path("rows").findValuesAsText("id")).contains(taskId);
        mvc.perform(post("/api/materials/" + materialId + "/archive").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("revision", 1, "reason", "清理重复测试稿")))
                .with(user("collector").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        assertThat(getBody("/api/tasks?subjectId=" + subjectId).path("rows").findValuesAsText("id")).doesNotContain(taskId);
    }

    @Test
    void parsesReasoningWrappedModelJsonAndSafeRedirects() throws Exception {
        JsonNode thinking = modelService.jsonObject("<think>先分析原文结构</think>\n```json\n{\"title\":\"高血压指南\"}\n```");
        assertThat(thinking.path("title").asText()).isEqualTo("高血压指南");
        JsonNode prose = modelService.jsonObject("整理结果如下：\n{\"summary\":\"摘要内容\"}\n以上供审核参考。");
        assertThat(prose.path("summary").asText()).isEqualTo("摘要内容");

        var resolved = SourceHttp.resolveRedirect(java.net.URI.create("https://example.org/docs/index.html"), "/files/new guide.pdf");
        assertThat(resolved.toString()).isEqualTo("https://example.org/files/new%20guide.pdf");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                SourceHttp.resolveRedirect(java.net.URI.create("https://example.org/"), "javascript:alert(1)"))
                .isInstanceOf(IOException.class).hasMessage("来源重定向地址无效");
    }

    @Test
    void returnsFriendlyChineseValidationAndSyntaxErrors() throws Exception {
        mvc.perform(post("/api/tasks").contentType(MediaType.APPLICATION_JSON)
                .content("{bad-json").with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请求内容格式无效，请检查后重试"));
        mvc.perform(post("/api/tasks").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("name", "", "mode", "URL", "captureMode", "SINGLE",
                        "resultLimit", 1, "intervalMinutes", 0, "scheduleMode", "MANUAL")))
                .with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请核对输入内容：必填项不能为空"));
    }

    @Test
    void refreshesExpiredCdssTokenAutomaticallyOnUnauthorized() {
        cdssClient.verifyConnection();
        EXPIRE_NEXT_AUTH.set(1);
        try {
            assertThat(cdssClient.verifyConnection().isArray()).isTrue();
            assertThat(EXPIRE_NEXT_AUTH.get()).isZero();
        } finally {
            EXPIRE_NEXT_AUTH.set(0);
        }
    }

    @Test
    void persistsStructuredAiKnowledgeReviewAcrossDraftAndPendingStates() throws Exception {
        String originalText = "成人空腹静脉血\n血清样本检测须在采血后2小时内离心分离，避免溶血干扰结果。";
        var uploaded = body(mvc.perform(multipart("/api/materials/upload").file(new MockMultipartFile("file",
                "ai-review-sample.txt", "text/plain", originalText.getBytes(StandardCharsets.UTF_8)))
                .param("title", "AI审核回归示例检验指南")
                .with(user("collector").roles("ADMIN")).with(csrf())));
        String materialId = uploaded.path("materialId").asText();
        String material = "/api/materials/" + materialId;
        postBody(material + "/decision", Map.of("revision", 1, "approved", true, "sourceAbstract", "空腹静脉血清检验说明。"));

        var draft = postBody(material + "/drafts", Map.of("typeCode", "8-1", "knowledgeClass", "08", "useAi", false));
        String draftId = draft.path("id").asText();
        String endpoint = "/api/knowledge/" + draftId;
        draft = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(),
                "title", "AI审核回归示例检验指南",
                "summary", "本检验用于评估成人相关血清指标，采样前待核实具体离心时间限制，结合临床症状综合判读，具体参考范围由本院实验室依据验证流程确定。",
                "fields", Map.of("sampleGather", "空腹静脉血清，待核实分离时间",
                        "clinicalMean", "用于辅助临床评估，结果须结合病史和其他检查综合分析，不能单独作为诊断依据。"),
                "relations", Map.of(), "knowledgeClass", "08"));

        var firstReview = postBody(endpoint + "/pre-review", Map.of("revision", draft.path("revision").asInt()));
        assertThat(MODEL_REQUEST.get()).contains("generatedFields").contains("空腹静脉血清，待核实分离时间");
        assertThat(firstReview.path("recommendation").asText()).isEqualTo("REVISE");
        assertThat(firstReview.path("conclusion").asText()).contains("补充");
        assertThat(firstReview.path("items")).hasSize(1);
        assertThat(firstReview.path("items").get(0).path("field").asText()).isEqualTo("标本采集");
        assertThat(firstReview.path("items").get(0).path("severity").asText()).isEqualTo("HIGH");
        assertThat(firstReview.path("items").get(0).path("quote").asText()).isEqualTo("成人空腹静脉血 血清样本检测须在采血后2小时内离心分离");
        assertThat(firstReview.path("draftRevision").asInt()).isEqualTo(draft.path("revision").asInt());

        var rereadDetail = getBody(endpoint);
        assertThat(rereadDetail.path("aiReview").path("recommendation").asText()).isEqualTo("REVISE");
        assertThat(rereadDetail.path("aiReview").path("items").get(0).path("quote").asText()).contains("2小时内离心分离");
        var listRow = getBody("/api/knowledge?materialId=" + materialId).path("rows").get(0);
        assertThat(listRow.path("aiRecommendation").asText()).isEqualTo("REVISE");
        assertThat(listRow.path("aiReviewRevision").asInt()).isEqualTo(draft.path("revision").asInt());

        var updated = putBody(endpoint, Map.of("revision", draft.path("revision").asInt(),
                "title", "AI审核回归示例检验指南",
                "summary", "本检验用于评估成人相关血清指标并辅助临床诊断评估，标本采集后须在2小时内离心分离血清并避免溶血干扰，结果应结合患者临床症状、病史及其他相关检查结果综合判读，具体检测方法与参考范围由各医疗机构实验室依据本地已验证流程确定。",
                "fields", Map.of("sampleGather", "成人空腹静脉血，采血后2小时内离心分离血清，避免溶血。",
                        "clinicalMean", "用于辅助临床评估，结果须结合病史和其他检查综合分析，不能单独作为诊断依据。"),
                "relations", Map.of(), "knowledgeClass", "08"));
        var pending = postBody(endpoint + "/submit", Map.of("revision", updated.path("revision").asInt()));
        // Edited before submit -> AI review from earlier revision stays stale until re-run.
        assertThat(getBody(endpoint).path("aiReview").path("draftRevision").asInt()).isEqualTo(draft.path("revision").asInt());
        var secondReview = postBody(endpoint + "/pre-review", Map.of("revision", pending.path("revision").asInt()));
        assertThat(secondReview.path("recommendation").asText()).isEqualTo("PASS");
        assertThat(secondReview.path("items")).isEmpty();
        assertThat(secondReview.path("draftRevision").asInt()).isEqualTo(pending.path("revision").asInt());
        assertThat(getBody(endpoint).path("aiReview").path("recommendation").asText()).isEqualTo("PASS");

        // Submitting an unchanged AI-reviewed draft carries forward its AI review revision automatically.
        var carried = postBody(material + "/drafts", Map.of("typeCode", "1", "knowledgeClass", "01", "useAi", false));
        String carriedEndpoint = "/api/knowledge/" + carried.path("id").asText();
        postBody(carriedEndpoint + "/pre-review", Map.of("revision", carried.path("revision").asInt()));
        var submittedUnchanged = postBody(carriedEndpoint + "/submit", Map.of("revision", carried.path("revision").asInt()));
        assertThat(getBody(carriedEndpoint).path("aiReview").path("draftRevision").asInt())
                .isEqualTo(submittedUnchanged.path("revision").asInt());

        // Ensure unsubmitted draft with persisted AI review can be deleted cleanly without FK errors.
        var extra = postBody(material + "/drafts", Map.of("typeCode", "1", "knowledgeClass", "01", "useAi", false));
        String extraEndpoint = "/api/knowledge/" + extra.path("id").asText();
        postBody(extraEndpoint + "/pre-review", Map.of("revision", extra.path("revision").asInt()));
        mvc.perform(delete(extraEndpoint).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("revision", extra.path("revision").asInt(), "reason", "清理多余草稿")))
                        .with(user("collector").roles("ADMIN")).with(csrf()))
                .andExpect(status().isNoContent());
    }

    private static String base() { return "http://127.0.0.1:" + REMOTE.getAddress().getPort(); }

    private static HttpServer remote() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    String path = exchange.getRequestURI().getPath();
                    byte[] request = exchange.getRequestBody().readAllBytes();
                    if (path.startsWith("/identity-")) {
                        boolean mirror = path.equals("/identity-body-mirror");
                        String variant = path.equals("/identity-doi-version") ? "同行校对的替代版。"
                                : mirror && exchange.getRequestURI().getRawQuery() != null ? "出版方更正了原文实质内容。" : "";
                        String chrome = mirror ? "镜像站页脚修订" : "原发布站导航";
                        byte[] page = """
                                <html><head><title>同一文献指纹回归</title><meta name="citation_doi" content="10.60000/medcapture.fixture"></head>
                                <body><nav>%s</nav><main><h1>同一文献指纹回归</h1><p>%s</p><p>%s</p></main><footer>%s</footer></body></html>
                                """.formatted(chrome, "该段为测试采集查重的公开文献结构样本，包含可读取的完整医学原文正文。".repeat(8),variant,chrome)
                                .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "text/html;charset=utf-8");
                        exchange.sendResponseHeaders(200, page.length);
                        exchange.getResponseBody().write(page);
                        return;
                    }
                    if (path.equals("/target-check-denied")) {
                        exchange.sendResponseHeaders(403, -1);
                        return;
                    }
                    String sample = switch (path) {
                        case "/target-check-paper" -> "<html><head><title>地址检测样本文献</title></head><body><article>完整样本正文。</article></body></html>";
                        case "/target-check-verification" -> "<html><head><title>百度安全验证</title></head><body><h1>请验证</h1><a href=\"/verify\">继续</a></body></html>";
                        case "/quality-list" -> """
                                <html><body><a href="/col/col620/index.html">更多</a>
                                <a href="/quality-announcement">2026年第三批指南共识立项公示</a>
                                <a href="/quality-interview">心血管领域研究进展</a>
                                <a href="/quality-empty">健康资料</a>
                                <a href="/quality-publication">更多</a><a href="/quality-instructions">医学检查…</a>
                                <a href="/quality-guide.txt">更多</a></body></html>
                                """;
                        case "/quality-interview" -> "<html><body><h1>张教授专访：心血管领域研究进展</h1><p>会务访谈</p></body></html>";
                        case "/quality-empty" -> "<html><body><h1>网站资料</h1><p>欢迎浏览网站</p></body></html>";
                        case "/quality-publication" -> """
                                <html><head><title>网站栏目</title><meta name="ArticleTitle" content="心血管研究完整题名"></head>
                                <body><article><h1>心血管研究完整题名</h1><p>%s</p><h2>参考文献</h2><p>期刊引文</p></article></body></html>
                                """.formatted("这是一篇用于测试采集规则的心血管医学研究，记录学术综述结构与引文格式。".repeat(6));
                        case "/quality-instructions" -> """
                                <html><body><main><h1>医学检查须知</h1><p>%s</p></main></body></html>
                                """.formatted("检查前准备与检查方法。此段为用于回归测试的示例文本，用以覆盖无期刊引文的检查须知。".repeat(5));
                        case "/quality-guide.txt" -> "synthetic attachment";
                        default -> null;
                    };
                    if (sample != null) {
                        byte[] bytes = sample.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", path.endsWith(".txt") ? "text/plain" : "text/html;charset=utf-8");
                        exchange.sendResponseHeaders(200,bytes.length);
                        exchange.getResponseBody().write(bytes);
                        return;
                    }
                    if (path.startsWith("/source")) {
                        if (path.equals("/source-transient") && SOURCE_ATTEMPTS.incrementAndGet() == 1) {
                            exchange.getResponseHeaders().set("Retry-After","0");
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }
                        String variant = path.equals("/source") ? "" : " " + path;
                        byte[] page = ("<html><head><title>Fixture article</title></head><body><article>Fixture article text"
                                + variant + "</article></body></html>")
                                .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "text/html;charset=utf-8");
                        exchange.sendResponseHeaders(200, page.length);
                        exchange.getResponseBody().write(page);
                        return;
                    }
                    if (path.equals("/api/upload/view/knowledge-affix/journal.txt")) {
                        byte[] bytes="Native literature".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);return;
                    }
                    if (path.startsWith("/api/upload/view/") && REMOTE_FILES.containsKey(path.substring(17))) {
                        byte[] bytes = REMOTE_FILES.get(path.substring(17));
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                        return;
                    }
                    int code = 200;
                    if (!"/api/login".equals(path) && path.startsWith("/api/")
                            && exchange.getRequestHeaders().getFirst("Authorization") != null
                            && EXPIRE_NEXT_AUTH.compareAndSet(1, 0)) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    Object response = switch (path) {
                        case "/api/login" -> ok(Map.of("access_token", "fixture-token", "expires_in", 600));
                        case "/search" -> {
                            String query = exchange.getRequestURI().getQuery();
                            if (query.contains("paged-fixture")) {
                                int page = Integer.parseInt(query.substring(query.lastIndexOf("pageno=") + 7));
                                yield Map.of("results", java.util.stream.IntStream.range(0,20)
                                        .mapToObj(i -> Map.of("title", "Page item " + i, "url", base() + "/source-" + (page * 19 + i))).toList());
                            }
                            yield Map.of("results", List.of(Map.of("title","A fixture","url",base() + "/source-select-a"),
                                    Map.of("title","B fixture","url",base() + "/source-select-b")));
                        }
                        case "/api/parameter/find-by-name" -> {
                            try (var in = WorkflowIntegrationTest.class.getResourceAsStream("/cdss/knowledge-templates.json")) {
                                yield ok(Map.of("parameterValue", new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                            }
                        }
                        case "/api/knowledge/get-statistics-by-status" -> ok(List.of(Map.of("itemClass","1","itemName","疾病知识"),
                                Map.of("itemClass","8","childType","8-1","itemName","检验知识"),
                                Map.of("itemClass","8","childType","8-2","itemName","检查知识"),
                                Map.of("itemClass","6","itemName","药品说明书"),Map.of("itemClass","17","itemName","临床指南")));
                        case "/api/knowledge/get-class-tree" -> ok(referenceFailure?List.of():List.of(
                                Map.of("knowledgeClass","01","knowledgeClassName","疾病","upperClass","00"),
                                Map.of("knowledgeClass","1001","knowledgeClassName","诊断依据","upperClass","01"),
                                Map.of("knowledgeClass","1005","knowledgeClassName","健康教育","upperClass","01"),
                                Map.of("knowledgeClass","08","knowledgeClassName","检验检查","upperClass","00"),
                                Map.of("knowledgeClass","17","knowledgeClassName","临床指南知识","upperClass","00"),
                                Map.of("knowledgeClass","1701","knowledgeClassName","心血管内科","upperClass","17"),
                                Map.of("knowledgeClass","170103","knowledgeClassName","高血压","upperClass","1701"),
                                Map.of("knowledgeClass","1705","knowledgeClassName","内分泌科","upperClass","17"),
                                Map.of("knowledgeClass","170506","knowledgeClassName","肾上腺疾病","upperClass","1705")));
                        case "/api/dict/findMapPage" -> ok(List.of(Map.of("code","1","name","是","id","fixture-one","validFlag",1)));
                        case "/api/knowledge-dict/icd10/query" -> Map.of("code",0,"success",true,"total",1,"data",
                                List.of(Map.of("id","fixture-icd","name","Test condition","code","T01","source","国家临床版2.0","validFlag",1)));
                        case "/api/knowledge-dict/icd10/find-by-id" -> ok(switch (form(request).get("id")) {
                            case "fixture-icd" -> Map.of("id","fixture-icd","name","Test condition","code","T01","source","国家临床版2.0","validFlag",1);
                            case "fixture-dcm" -> Map.of("id","fixture-dcm","name","扩张型心肌病","code","I42.000","source","国家临床版2.0","validFlag",1);
                            case null, default -> Map.of();
                        });
                        case "/api/knowledge-dict/lab/find-labItem-by-id" -> {
                            String id = form(request).get("id");
                            yield ok(List.of("lab-A","lab-B","lab-C").contains(id)
                                    ? Map.of("id",id,"name","项目 "+id.substring(4),"code",id,"validFlag",1) : Map.of());
                        }
                        case "/v1/chat/completions" -> {
                            MODEL_REQUEST.set(new String(request, StandardCharsets.UTF_8));
                            if (MODEL_REQUEST.get().contains("Foreign output fixture")) {
                                var messages = WIRE.readTree(request).path("messages");
                                var input = WIRE.readTree(messages.get(1).path("content").asText());
                                String language = input.path("outputLanguage").asText();
                                boolean chinese = "zh-CN".equals(language);
                                String content = WIRE.writeValueAsString(Map.of(
                                        "title", chinese ? "影像方向比较" : "Image orientation comparison",
                                        "summary", chinese ? "文档比较了两种影像方向。" : "The document compares 2 image orientations.",
                                        "fields",Map.of(),"evidenceIds",List.of(1)));
                                yield Map.of("choices",List.of(Map.of("message",Map.of("content",content))));
                            }
                            if (MODEL_REQUEST.get().contains("Endocrine guide classification fixture")) {
                                String classCode = MODEL_REQUEST.get().contains("without a valid class") ? "179999" : "1705";
                                yield Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",WIRE.writeValueAsString(
                                        Map.of("title","Endocrine guide classification fixture","summary","Reviewed original evidence.",
                                                "suggestedClassCode",classCode,"classReason","Endocrine topic","fields",Map.of(),"evidenceIds",List.of(1)))))));
                            }
                            if (MODEL_REQUEST.get().contains("focused-fixture")) {
                                var focus = WIRE.readTree(WIRE.readTree(request).path("messages").get(1).path("content").asText());
                                int page = focus.path("knowledgeClassCode").asText().equals("1001") ? 2 : 3;
                                int id = 0;
                                for (JsonNode passage : focus.path("sourcePassages")) if (passage.path("pdfPage").asInt()==page) {
                                    id = passage.path("id").asInt();
                                    break;
                                }
                                yield Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",WIRE.writeValueAsString(
                                        Map.of("title","Scoped model title","summary","Scoped model summary","fields",Map.of(),
                                                "targetSupported",true,"knowledgeClassSupported",true,"evidenceIds",List.of(id)))))));
                            }
                            if (EMPTY_ANALYSIS.compareAndSet(1,0)) {
                                yield Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content","{}"))));
                            }
                            if (MODEL_REQUEST.get().contains("findings")) {
                                if (MODEL_REQUEST.get().contains("Collection evidence continuation fixture")) {
                                    yield Map.of("choices",List.of(Map.of("finish_reason","length","message",Map.of("content",""))));
                                }
                                if (MODEL_REQUEST.get().contains("AI审核回归示例")) {
                                    String content = MODEL_REQUEST.get().contains("待核实")
                                            ? WIRE.writeValueAsString(Map.of(
                                                    "recommendation", "REVISE",
                                                    "conclusion", "标本采集缺少2小时内离心分离的限定，建议补充后通过。",
                                                    "findings", List.of(Map.of(
                                                            "field", "标本采集",
                                                            "severity", "HIGH",
                                                            "note", "原文档明确要求采血后2小时内离心分离并避免溶血，建议补充完整。",
                                                            "quote", "成人空腹静脉血 血清样本检测须在采血后2小时内离心分离"))))
                                            : WIRE.writeValueAsString(Map.of(
                                                    "recommendation", "PASS",
                                                    "conclusion", "生成内容与原文档一致，关键限定完整，建议通过。",
                                                    "findings", List.of()));
                                    yield Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", content))));
                                }
                                yield Map.of("choices", List.of(Map.of("finish_reason", "stop", "message",
                                        Map.of("content", "{\"findings\":[\"核对原文所述研究对象和限定条件\"]}"))));
                            }
                            if (MODEL_REQUEST.get().contains("Collection evidence continuation fixture")) {
                                var input = WIRE.readTree(WIRE.readTree(request).path("messages").get(1).path("content").asText());
                                int id = 0;
                                for (JsonNode passage : input.path("sourcePassages")) if (passage.path("pdfPage").asInt()==2) {
                                    id = passage.path("id").asInt();
                                    break;
                                }
                                yield Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",WIRE.writeValueAsString(
                                        Map.of("title","Collection evidence continuation fixture","summary","Synthetic reviewed abstract",
                                                "fields",Map.of(),"evidenceIds",List.of(id)))))));
                            }
                            if (MODEL_REQUEST.get().contains("sourceScope")) {
                                int evidence = MODEL_REQUEST.get().contains("项目 C") && !allowTargetC ? 999 : 1;
                                String content = "{\"title\":\"Synthetic manual\",\"sourceScope\":\"" + MODEL_MANUAL_SCOPE.get()
                                        + "\",\"targetSupported\":true,\"evidenceId\":" + evidence + ",\"summary\":\"本示例检验用于临床评估，结果应结合原件所述适用对象、方法和限制综合解释。具体参数应按多机构依据及本院验证流程判读。\","
                                        + "\"fields\":{\"sampleGather\":\"血清标本\",\"clinicalMean\":\"结果用于辅助临床评估，不能脱离病史和其他检查单独解释。\"}}";
                                yield Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", content))));
                            }
                            yield Map.of("choices", java.util.List.of(Map.of("finish_reason", "stop", "message",
                                    Map.of("content", "{\"title\":\"Synthetic PDF\",\"summary\":\"Synthetic reviewed abstract\","
                                            + "\"fields\":{\"mainBody\":\"unapprovedMainBody\"}}"))));
                        }
                        case "/api/knowledge/save" -> {
                            var fields = form(request);
                            var layout = (com.fasterxml.jackson.databind.node.ObjectNode) WIRE.readTree(fields.get("content"));
                            if (layout.path("content").path("references").isTextual()) {
                                layout.withObjectProperty("content").put("references",
                                        layout.path("content").path("references").asText().replace(" target=\"_blank\"", ""));
                                fields.put("content",layout.toString());
                            }
                            String id = fields.get("id");
                            if (id != null) {
                                var target = TARGET_ID.equals(id) ? SAVED_FORM.get() : BUSINESS_RECORDS.get(id);
                                if ("8".equals(fields.get("type"))) {
                                    if (!target.get("childType").equals(fields.get("childType"))) yield Map.of("code",1,"success",false,"message","缺少匹配的检验检查子类");
                                    target.put("itemIds",fields.getOrDefault("itemIds[0]",""));
                                }
                                UPDATES.incrementAndGet();
                                target.putAll(fields);
                                if ("1".equals(target.get("isStart"))) target.put("isStart", "0");
                                if (id.equals(INTERRUPT_UPDATE.getAndSet(null))) {
                                    code = 502;
                                    yield Map.of("message", "Response interrupted after update");
                                }
                                yield ok(target);
                            }
                            if (fields.get("name").startsWith("collector-seed-")) {
                                String createdId = fields.get("name").substring("collector-seed-".length());
                                var created = new ConcurrentHashMap<>(fields);
                                created.put("id", createdId);
                                created.put("isStart", "0");
                                created.put("releaseStatus", "0");
                                created.put("lockStatus", "0");
                                BUSINESS_RECORDS.put(createdId, created);
                                if (createdId.equals(INTERRUPT_CREATE_RESPONSE.get())) {
                                    INTERRUPT_CREATE_RESPONSE.set(null);
                                    code = 502;
                                    yield Map.of("message", "Create response interrupted without a returned ID");
                                }
                                yield ok(created);
                            }
                            CREATES.incrementAndGet();
                            SAVED_FORM.set(fields);
                            INTERRUPT_FIRST_CREATE_READ.set(1);
                            yield ok(saved());
                        }
                        case "/api/knowledge/query" -> queryBusiness(form(request));
                        case "/api/knowledge/audit/get-knowledge-audit" -> {
                            String id = form(request).get("knowledgeId");
                            yield ok(Map.of("id",id,"knowledgeId",id,"releaseStatus",BUSINESS_RECORDS.get(id).get("releaseStatus")));
                        }
                        case "/api/knowledge/audit/cancel-release", "/api/knowledge/stop-knowledge" -> {
                            var record = BUSINESS_RECORDS.get(form(request).get("id"));
                            record.put("isStart","0");
                            record.put("releaseStatus","2");
                            yield ok(Map.of());
                        }
                        case "/api/knowledge/onekey-audit-start" -> {
                            var record = BUSINESS_RECORDS.get(form(request).get("id"));
                            record.put("isStart","1");
                            record.put("releaseStatus","1");
                            yield ok(Map.of());
                        }
                        case "/api/knowledge/delete" -> {
                            var record = BUSINESS_RECORDS.get(form(request).get("id"));
                            record.put("validFlag","-1");
                            yield ok(Map.of());
                        }
                        case "/api/knowledge/find-by-id" -> {
                            String id = form(request).get("id");
                            if (TARGET_ID.equals(id) && INTERRUPT_FIRST_CREATE_READ.getAndSet(0) > 0) {
                                code = 502;
                                yield Map.of("message", "Create ID returned before the readback was interrupted");
                            }
                            if(LIBRARY_ARTICLE.equals(id)) yield ok(Map.of("id",id,"type","31","knowledgeClass","170103",
                                    "validFlag",1,"name","Native journal","content",Map.of("content",Map.of("abstract","Source abstract"))));
                            var found = TARGET_ID.equals(id) ? saved() : BUSINESS_RECORDS.get(id);
                            if (found != null && "8".equals(found.get("type"))) {
                                var nativeItem = new LinkedHashMap<String,Object>(found);
                                String item = found.getOrDefault("itemIds","");
                                nativeItem.put("itemIds",item.isBlank() ? List.of() : List.of(item));
                                yield ok(nativeItem);
                            }
                            if (found != null && found.containsKey("icd10Ids[0]")) {
                                var nativeItem = new LinkedHashMap<String,Object>(found);
                                nativeItem.put("icd10Ids", List.of(found.get("icd10Ids[0]")));
                                yield ok(nativeItem);
                            }
                            yield ok(found);
                        }
                        case "/api/upload" -> {
                            String multipart = new String(request,StandardCharsets.ISO_8859_1);
                            var name = java.util.regex.Pattern.compile("filename=\\\"([^\\\"]+)\\\"").matcher(multipart);
                            if (!name.find()) throw new AssertionError("Missing original filename");
                            var folder = java.util.regex.Pattern.compile("name=\"knowledgeClassName\"\r\n\r\n([^\r\n]+)").matcher(multipart);
                            if (!folder.find()) throw new AssertionError("Missing attachment directory");
                            String fileName = new String(name.group(1).getBytes(StandardCharsets.ISO_8859_1),StandardCharsets.UTF_8);
                            String storage = "knowledgeAffix/" + folder.group(1) + "/" + fileName;
                            String rejected = REJECT_ATTACHMENT.get();
                            if (rejected != null && fileName.endsWith(rejected) && REJECT_ATTACHMENT.compareAndSet(rejected, null)) {
                                yield Map.of("code", 1, "success", false, "message", "图片附件被测试接口拒绝");
                            }
                            int start = multipart.indexOf("\r\n\r\n",name.end()) + 4;
                            int end = multipart.lastIndexOf("\r\n--");
                            REMOTE_FILES.put(storage, Arrays.copyOfRange(request,start,end));
                            FILE_WRITES.computeIfAbsent(storage,k -> new AtomicInteger()).incrementAndGet();
                            yield ok(Map.of("url",storage));
                        }
                        case "/api/knowledge/query-affix" -> {
                            String id = form(request).get("knowledgeId");
                            if(LIBRARY_ARTICLE.equals(id)) yield ok(List.of(Map.of("id","journal-file","knowledgeAffix","knowledge-affix/journal.txt","affixName","journal.txt")));
                            var urls = TARGET_ID.equals(id) ? List.copyOf(AFFIXES.values()) : BUSINESS_AFFIXES.getOrDefault(id, List.of());
                            yield ok(urls.stream().map(url -> Map.of("knowledgeAffix",url,"id",
                                    BUSINESS_AFFIX_IDS.getOrDefault(url,url.substring(url.lastIndexOf('/')+1)),
                                    "affixName",BUSINESS_AFFIX_NAMES.getOrDefault(url,"指南原件.pdf"))).toList());
                        }
                        case "/api/knowledge/save-affix" -> {
                            var fields = form(request);
                            String id = fields.get("knowledgeId");
                            String attachment = fields.get("knowledgeAffix");
                            BUSINESS_AFFIX_NAMES.put(attachment,fields.get("affixName"));
                            if (BUSINESS_RECORDS.containsKey(id)) {
                                var urls = new ArrayList<>(BUSINESS_AFFIXES.getOrDefault(id, List.of()));
                                urls.removeIf(url -> fields.get("id").equals(BUSINESS_AFFIX_IDS.get(url)));
                                BUSINESS_AFFIX_IDS.put(attachment,fields.get("id"));
                                urls.add(attachment);
                                BUSINESS_AFFIXES.put(id, urls);
                                mockNativeAttachmentLinks(BUSINESS_RECORDS.get(id),urls);
                                yield ok(fields);
                            }
                            BINDS.incrementAndGet();
                            AFFIXES.put(fields.get("id"),attachment);
                            mockNativeAttachmentLinks(SAVED_FORM.get(),List.copyOf(AFFIXES.values()));
                            code = 502;
                            yield Map.of("message", "Response interrupted after binding");
                        }
                        default -> {
                            code = 404;
                            yield Map.of("path", path);
                        }
                    };
                    byte[] payload = WIRE.writeValueAsBytes(response);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(code, payload.length);
                    exchange.getResponseBody().write(payload);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> ok(Object data) { return Map.of("code", 0, "success", true, "data", data); }

    private static void mockNativeAttachmentLinks(Map<String,String> record, List<String> paths)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        var layout = (com.fasterxml.jackson.databind.node.ObjectNode) WIRE.readTree(record.get("content"));
        layout.withObjectProperty("content").put("references",paths.stream()
                .map(path -> "<p><a target=\"_blank\" href=\"/api/upload/view/"+path+"?preview=1\">"+
                        CdssClient.pdfFileName(path)+"</a></p>").collect(Collectors.joining()));
        record.put("content",layout.toString());
    }

    private static Map<String, String> saved() {
        var result = new LinkedHashMap<>(SAVED_FORM.get());
        result.put("id", TARGET_ID);
        return result;
    }

    private static Map<String, Object> queryBusiness(Map<String, String> filters) {
        var rows = new ArrayList<>(BUSINESS_RECORDS.values());
        if (SAVED_FORM.get() != null) rows.add(saved());
        var matching = rows.stream().filter(row -> row.get("type").equals(filters.get("type")))
                .filter(row -> filters.get("id") == null || filters.get("id").equals(row.get("id")))
                .filter(row -> filters.get("validFlag") == null || filters.get("validFlag").equals(row.getOrDefault("validFlag","1")))
                .filter(row -> filters.get("knowledgeClass") == null || filters.get("knowledgeClass").equals(row.get("knowledgeClass")))
                .filter(row -> row.getOrDefault("source", "").toLowerCase(java.util.Locale.ROOT)
                        .contains(filters.getOrDefault("source", "").toLowerCase(java.util.Locale.ROOT)))
                .filter(row -> row.get("name").toLowerCase(java.util.Locale.ROOT)
                        .contains(filters.getOrDefault("name", "").toLowerCase(java.util.Locale.ROOT))).toList();
        return Map.of("code", 0, "success", true, "data", matching, "total", matching.size());
    }

    private static Map<String, String> form(byte[] body) {
        return Arrays.stream(new String(body, StandardCharsets.UTF_8).split("&")).map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(parts -> URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        parts -> URLDecoder.decode(parts.length == 1 ? "" : parts[1], StandardCharsets.UTF_8)));
    }
}
