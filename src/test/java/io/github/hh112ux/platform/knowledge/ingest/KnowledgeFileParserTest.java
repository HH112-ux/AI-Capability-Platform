package io.github.hh112ux.platform.knowledge.ingest;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.github.hh112ux.platform.common.ApiException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class KnowledgeFileParserTest {
    private final KnowledgeFileParser parser = new KnowledgeFileParser();

    @Test
    void readsUtf8TextAndMarkdownAndRejectsUnknownBinaryOrOversizedContent() {
        assertEquals("测试", parser.parse("中文.txt", "\uFEFF测试".getBytes(UTF_8)).text());
        assertEquals("# Éclat", parser.parse("Doc.MD", "# Éclat".getBytes(UTF_8)).text());
        reject("INVALID_KNOWLEDGE_FILE", "bad.txt", new byte[]{(byte) 0xff});
        reject("INVALID_KNOWLEDGE_FILE", "bad.txt", new byte[]{0});
        reject("INVALID_KNOWLEDGE_FILE", "bad.md", "  ".getBytes(UTF_8));
        reject("INVALID_KNOWLEDGE_FILE", "bad.doc", new byte[]{42});
        reject("INVALID_KNOWLEDGE_FILE", "bad.pdf", "plain".getBytes(UTF_8));
        reject("INVALID_FILENAME", "../danger.docx", new byte[]{42});
        reject("UNSUPPORTED_KNOWLEDGE_FILE", "file.bin", new byte[]{42});
        reject("KNOWLEDGE_FILE_TOO_LARGE", "big.txt", "x".repeat(1_000_001).getBytes(UTF_8));
        reject("KNOWLEDGE_FILE_TOO_LARGE", "big.pdf", new byte[KnowledgeFileParser.MAX_FILE_BYTES + 1]);
    }

    @Test
    void extractsPdfTextAndRejectsImageOnlyDocuments() throws Exception {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var encoded = new ByteArrayOutputStream();
            doc.save(encoded);
            reject("INVALID_KNOWLEDGE_FILE", "blank.pdf", encoded.toByteArray());
            try (var content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 500);
                content.showText("Visible PDF text");
                content.endText();
            }
            encoded.reset();
            doc.save(encoded);
            assertTrue(parser.parse("sample.pdf", encoded.toByteArray()).text().contains("Visible PDF text"));
        }
    }

    @Test
    void extractsWordRunsAndTablesAndRejectsDtdAndLargeZipEntries() throws Exception {
        String xml = """
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>文档</w:t><w:tab/><w:t>标题</w:t></w:r></w:p>
                    <w:tbl><w:tr><w:tc><w:p><w:r><w:t>表格</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                  </w:body>
                </w:document>
                """;
        assertEquals("文档\t标题\n表格\n", parser.parse("sample.docx", zip(xml)).text());
        reject("INVALID_KNOWLEDGE_FILE", "bad.docx", zip("<!DOCTYPE document>" + xml));
        reject("INVALID_KNOWLEDGE_FILE", "bad.docx", zip("<other/>"));
        reject("KNOWLEDGE_FILE_TOO_LARGE", "too-big.docx", zip("a".repeat(16 * 1024 * 1024 + 1)));
    }

    private void reject(String code, String name, byte[] data) {
        assertEquals(code, assertThrows(ApiException.class, () -> parser.parse(name, data)).code());
    }

    private byte[] zip(String body) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(body.getBytes(UTF_8));
        }
        return bytes.toByteArray();
    }
}
