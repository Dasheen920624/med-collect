package com.medcollect;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;

class PdfOcrTest {
    @Test
    void targetsScannedPagesWithShortWatermarksAndPreservesTheirEvidencePageNumbers() throws Exception {
        try (var pdf = new PDDocument()) {
            var nativePage = new PDPage();
            var scannedPage = new PDPage();
            pdf.addPage(nativePage);
            pdf.addPage(scannedPage);
            String printed = "A digital page already has readable text.";
            try (var content = new PDPageContentStream(pdf,nativePage)) {
                line(content,printed);
            }
            try (var content = new PDPageContentStream(pdf,scannedPage)) {
                var image = LosslessFactory.createFromImage(pdf,new BufferedImage(20,20,BufferedImage.TYPE_BYTE_GRAY));
                content.drawImage(image,0,0,612,792);
                line(content,"Document copy");
            }
            var pages = PdfAnalysis.pages(pdf,false,2);
            assertThat(PdfOcr.needsRecognition(nativePage,pages.get(0).text())).isFalse();
            assertThat(PdfOcr.needsRecognition(scannedPage,pages.get(1).text())).isTrue();

            String scan = "Left column finishes the observations.\n\nRight column reports the results.";
            var selection = PdfAnalysis.select(pdf,new ParseScope("","",null,null),
                    List.of(pages.getFirst(),new PdfAnalysis.Page(2,scan,true)));
            assertThat(selection.excerpts()).containsExactly(
                    new PdfAnalysis.Excerpt(1,"",printed,true,false),
                    new PdfAnalysis.Excerpt(2,"",scan,true,true));
        }
    }

    private void line(PDPageContentStream content, String text) throws java.io.IOException {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
        content.newLineAtOffset(50,720);
        content.showText(text);
        content.endText();
    }
}
