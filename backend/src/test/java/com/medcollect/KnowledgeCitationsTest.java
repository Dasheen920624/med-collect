package com.medcollect;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class KnowledgeCitationsTest {
    private final Records.Material material = new Records.Material("fixture", "fixture", "fixture", "示例专题共识（修订版）",
            "PDF", "fixture.pdf", "application/pdf", 200, null, null, "手工上传", null, null, null, null,
            null, Records.MaterialStatus.APPROVED, 1, 1, null, null, null, null);

    @Test
    void readsLabeledDoiAndAuthorityFromTheMatchedOriginalPage() {
        var suggested = KnowledgeCitations.suggest(material, List.of(new PdfAnalysis.Page(2,
                "扫描页眉\n示例专题共识修订版中华医学会某专科分会工作组 概论\nOI：10．5555／fixture．2026．005通信作者")));
        assertThat(suggested.citation()).isEqualTo("中华医学会某专科分会《示例专题共识（修订版）》 DOI 10.5555/fixture.2026.005");
        assertThat(suggested.pdfPage()).isEqualTo(2);
    }

    @Test
    void ignoresAnUnrelatedTitleAndIdentifiersInReferences() {
        assertThat(KnowledgeCitations.suggest(material, List.of(new PdfAnalysis.Page(1,
                "示例医学杂志 2026年\n另外一篇专题共识\nDOI: 10.5555/unrelated"), new PdfAnalysis.Page(2,
                "示例医学杂志 2026年\n示例专题共识修订版\n参考文献\nDOI: 10.5555/reference"))))
                .isEqualTo(KnowledgeCitations.EMPTY);
    }
}
