package io.github.hh112ux.platform.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.time.Duration;

import io.github.hh112ux.platform.common.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

class ScanParserTest {
    @Test
    void disabledRejectsImageOnlyPdf() throws Exception {
        var pdf = ScanFixture.pdf(ScanFixture.FIRST, "", ScanFixture.LAST);
        var error = assertThrows(ApiException.class, () -> new KnowledgeFileParser().parseDocument("scan.pdf", pdf));
        assertEquals("INVALID_KNOWLEDGE_FILE", error.code());
    }

    @Test
    @EnabledIfSystemProperty(named = "k02.vision", matches = ".+")
    void localVisionReadsPhysicalPagesOnlyThroughUploadSpi() throws Exception {
        var parser = new IsolatedFileParser(new ParserProperties("", Duration.ofSeconds(60), 1, 192),
                new SimpleMeterRegistry());
        parser.configureOcr(System.getProperty("k02.vision"));
        var pdf = ScanFixture.pdf(ScanFixture.FIRST, "", ScanFixture.LAST);
        assertEquals("INVALID_KNOWLEDGE_FILE",
                assertThrows(ApiException.class, () -> parser.parse("scan.pdf", pdf)).code());
        var result = parser.parseDocument("scan.pdf", pdf);
        assertEquals(ScanFixture.FIRST + "\f\f" + ScanFixture.LAST + "\f", result.text());
        assertEquals(java.util.List.of(
                new ScanPageController.Page(1, ScanFixture.FIRST, 0, 30, false, null),
                new ScanPageController.Page(2, "", 31, 31, true, null),
                new ScanPageController.Page(3, ScanFixture.LAST, 32, 60, false, null)),
                ScanPageController.locate(result.text(), null, null));
    }

    @Test
    @EnabledIfSystemProperty(named = "k02.vision", matches = ".+")
    void chineseAndSparseSyntheticScans() throws Exception {
        var parser = new IsolatedFileParser(new ParserProperties("", Duration.ofSeconds(60), 1, 192),
                new SimpleMeterRegistry());
        parser.configureOcr(System.getProperty("k02.vision"));
        String label = "退款期限为十四天内";
        var result = parser.parseDocument("sample.pdf", ScanFixture.pdf(label, "OK"));
        var pages = ScanPageController.locate(result.text(), null, null);
        assertEquals(2, pages.size());
        assertEquals(label, pages.getFirst().text().replace(" ", ""));
        assertFalse(pages.getFirst().lowQuality());
        assertEquals("OK", pages.getLast().text());
        assertTrue(pages.getLast().lowQuality());
        System.out.println("K02 zh " + pages);
        assertEquals("INVALID_KNOWLEDGE_FILE", assertThrows(ApiException.class,
                () -> parser.parseDocument("blank.pdf", ScanFixture.pdf(""))).code());
    }

    @Test
    void textLayerBypassesUnavailableHelperWithoutOffsetChanges() throws Exception {
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(50, 500);
                stream.showText(ScanFixture.FIRST);
                stream.endText();
            }
            var out = new ByteArrayOutputStream();
            pdf.save(out);
            byte[] bytes = out.toByteArray();
            assertEquals(new KnowledgeFileParser().parseDocument("a.pdf", bytes),
                    new KnowledgeFileParser("/nonexistent/vision").parseDocument("a.pdf", bytes));
        }
    }

    @Test
    void sparsePagesAndCrossPageUtf16Offsets() {
        String text = "全文说明𠀀退款周期\f\fOK\f";
        var rows = ScanPageController.locate(text, null, null);
        assertEquals(3, rows.size());
        assertFalse(rows.getFirst().lowQuality());
        assertTrue(rows.get(1).lowQuality());
        assertTrue(rows.getLast().lowQuality());
        assertEquals("OK", text.substring(rows.getLast().startOffset(), rows.getLast().endOffset()));
        var range = ScanPageController.locate(text, 4, text.indexOf('K'));
        assertEquals(2, range.size());
        assertEquals(3, range.getLast().pageNumber());
        assertEquals(new ScanPageController.Citation(4, 10), range.getFirst().citation());
        assertEquals(new ScanPageController.Citation(0, 1), range.getLast().citation());
        assertThrows(ApiException.class, () -> ScanPageController.locate(text, 0, text.length() + 1));
        assertThrows(ApiException.class, () -> ScanPageController.locate(text, 5, 4));
    }
}
