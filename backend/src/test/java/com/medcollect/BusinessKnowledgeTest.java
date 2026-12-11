package com.medcollect;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

class BusinessKnowledgeTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BusinessKnowledge business = new BusinessKnowledge(json, null, null, null, null, null);

    @Test
    void verifiesNativePdfPreviewAfterTheBusinessSaveEncodesItsFilename() {
        String filename = "甲状旁腺 SPECT CT(2025版).pdf";
        String path = "knowledgeAffix/MedCollect/document/" + filename;
        String preview = "/api/upload/view/" + path + "?preview=1";
        String encoded = "/api/upload/view/knowledgeAffix/MedCollect/document/甲状旁腺%20SPECT%20CT%282025版%29.pdf?preview=1";
        var before = json.createObjectNode().put("name", "甲状旁腺断层显像");
        before.putArray("attachments").addObject().put("id", "file-1").put("type", "1").put("path", path).put("name", filename);
        before.putArray("itemIds").add("exam-1");
        var form = Map.of("name", "甲状旁腺断层显像", "content", content(preview, filename, "target=\"_blank\""));
        var plan = new BusinessKnowledge.Plan(BusinessKnowledge.Operation.UPDATE, "", null, List.of(), List.of(),
                before, "reviewed", form, false);
        ObjectNode saved = before.deepCopy();
        saved.put("content", content(encoded, filename, "rel=\"noopener noreferrer\""));

        assertThat(business.matchesUpdate(plan, saved, false)).isTrue();
        assertThat(business.attachmentReferencesOnly(saved, true)).isTrue();
        assertThat(business.readableAttachmentContent(saved, path, filename)).isNull();
        assertThat(business.nativePdfPreview(saved, path, filename)).isFalse();
        saved.put("content", content(encoded, filename, "target=\"_blank\""));
        assertThat(business.nativePdfPreview(saved, path, filename)).isTrue();
        saved.put("content", content(preview.replace("document/", "different-file/"), filename, ""));
        assertThat(business.matchesUpdate(plan, saved, false)).isFalse();
        assertThat(business.attachmentReferencesOnly(saved, true)).isFalse();
        saved.put("content", content(preview.replace("preview=1", "preview=0"), filename, ""));
        assertThat(business.matchesUpdate(plan, saved, false)).isFalse();
    }

    private String content(String href, String name, String attributes) {
        var layout = json.createObjectNode();
        layout.putArray("catalog").addObject().put("id", "references").put("label", "参考文献与原件");
        layout.putObject("content").put("summary", "已审核的说明书摘要")
                .put("references", "<p><a href=\"" + href + "\" " + attributes + ">" + name + "</a></p>");
        return layout.toString();
    }
}
