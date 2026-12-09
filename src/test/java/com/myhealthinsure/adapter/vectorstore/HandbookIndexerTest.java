package com.myhealthinsure.adapter.vectorstore;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;

class HandbookIndexerTest {

    @Test
    void theInsurersBrandBecomesBostonExceptInItsWebAndEmailAddresses() {
        var page = new Document(
                "Cigna Health and\nLife Insurance Co.: see www.cigna.com or ACAGrievance@CignaHealthcare.com",
                Map.of("page_number", 1));

        List<Document> renamed = HandbookIndexer.namedForPlan(List.of(page), "PPO-Gold");

        assertThat(renamed).singleElement().satisfies(d -> {
            assertThat(d.getText()).isEqualTo("Boston Health and\nLife Insurance Co.: "
                    + "see www.cigna.com or ACAGrievance@CignaHealthcare.com");
            assertThat(d.getMetadata()).containsEntry("page_number", 1);
        });
    }

    @Test
    void aPageWithNothingToRenameIsLeftAsItIs() {
        var page = new Document("No name here.", Map.of());

        assertThat(HandbookIndexer.namedForPlan(List.of(page), "PPO-Gold")).singleElement().isSameAs(page);
    }

    private static String renamed(String text, String planId) {
        return HandbookIndexer.namedForPlan(List.of(new Document(text, Map.of())), planId).get(0).getText();
    }

    @Test
    void thePdfsPlanNameBecomesTheNameOfThePlanTheChunksAreTaggedWithAlsoWhenWrapped() {
        assertThat(renamed("Cigna Health and Life Insurance Co.: Connect Silver 3250/4900 Indiv Medical/Rx Deductible "
                + "Coverage for: Individual & Family", "ppo-gold"))
                .isEqualTo("Boston Health and Life Insurance Co.: PPO Gold Coverage for: Individual & Family");
        assertThat(renamed("Plan: Connect Silver\n3250/4900 Indiv\nMedical/Rx Deductible. Call us.", "PPO-Gold"))
                .isEqualTo("Plan: PPO Gold. Call us.");
    }

    @Test
    void thePdfsPlanTypeBecomesThePlansType() {
        assertThat(renamed("Individual & Family | Plan Type: EPO \nThe SBC shows", "PPO-Gold"))
                .isEqualTo("Individual & Family | Plan Type: PPO \nThe SBC shows");
        assertThat(renamed("Plan Type:\nEPO, and an EPOCH note stays.", "PPO-Gold"))
                .isEqualTo("Plan Type:\nPPO, and an EPOCH note stays.");
        assertThat(renamed("Plan Type: EPO", "HMO-Silver")).as("a plan without a type").isEqualTo("Plan Type: EPO");
    }

    @Test
    void pagesAreReadAsPlainTextWithoutTheTablesColumnPadding(@TempDir Path folder) throws Exception {
        // Regression: a reader that kept the page layout filled chunks with spaces, which parted a
        // table row's label from its price: the specialist copay was answered as another row's.
        Path pdf = folder.resolve("handbook.pdf");
        try (var document = new PDDocument()) {
            for (String service : List.of("Primary care visit", "Specialist visit")) {
                var page = new PDPage();
                document.addPage(page);
                try (var content = new PDPageContentStream(document, page)) {
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                    content.beginText();
                    content.newLineAtOffset(40, 700);
                    content.showText(service);
                    content.newLineAtOffset(380, 0);
                    content.showText("$95 copayment/visit");
                    content.endText();
                }
            }
            document.save(pdf.toFile());
        }

        List<Document> pages = HandbookIndexer.readPages(pdf);

        assertThat(pages).extracting(page -> page.getText().strip())
                .containsExactly("Primary care visit $95 copayment/visit", "Specialist visit $95 copayment/visit");
        assertThat(pages.get(1).getMetadata())
                .containsEntry("page_number", 2).containsEntry("file_name", "handbook.pdf");
    }
}
