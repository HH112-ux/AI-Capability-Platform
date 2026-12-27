package io.github.hh112ux.platform.knowledge.ingest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipInputStream;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.spi.DocumentParserSpi;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.usermodel.Range;
import org.springframework.http.HttpStatus;

class KnowledgeFileParser implements DocumentParserSpi {
    static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    static final int MAX_TEXT = 1_000_000;
    private static final int MAX_PDF_PAGES = 250;
    private static final int MAX_WORD_XML = 16 * 1024 * 1024;
    private static final int MAX_EXPANDED_ARCHIVE = 32 * 1024 * 1024;
    private static final Set<String> WORD_NAMESPACES = Set.of(
            "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
            "http://purl.oclc.org/ooxml/wordprocessingml/main");

    private final String ocrExecutable;

    KnowledgeFileParser() {
        this("");
    }

    KnowledgeFileParser(String ocrExecutable) {
        this.ocrExecutable = ocrExecutable;
    }

    record Parsed(String mediaType, String text) {}

    @Override
    public ParsedDocument parseDocument(String filename, byte[] content) {
        Parsed parsed = parse(filename, content);
        return new ParsedDocument(parsed.mediaType(), parsed.text());
    }

    static String extension(String filename) {
        if (filename == null || filename.length() > 255 || filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0
                || filename.chars().anyMatch(Character::isISOControl) || filename.lastIndexOf('.') < 1) {
            throw ApiException.badRequest("INVALID_FILENAME", "A plain file name with an extension is required.");
        }
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        mediaType(extension);
        return extension;
    }

    static String mediaType(String extension) {
        return switch (extension) {
            case "txt" -> "text/plain";
            case "md", "markdown" -> "text/markdown";
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_KNOWLEDGE_FILE",
                    "Supported file types are PDF, DOC, DOCX, Markdown and TXT.");
        };
    }

    Parsed parse(String filename, byte[] bytes) {
        String extension = extension(filename);
        if (bytes.length > MAX_FILE_BYTES) {
            throw tooLarge();
        }
        if (bytes.length == 0) {
            throw invalid();
        }
        try {
            var result = new Parsed(mediaType(extension), switch (extension) {
                case "txt", "md", "markdown" -> utf8(bytes);
                case "pdf" -> pdf(bytes);
                case "doc" -> doc(bytes);
                case "docx" -> docx(bytes);
                default -> throw invalid();
            });
            if (result.text().length() > MAX_TEXT) {
                throw tooLarge();
            }
            if (result.text().isBlank() || result.text().indexOf(0) >= 0) {
                throw invalid();
            }
            return result;
        } catch (ApiException exception) {
            throw exception;
        } catch (IOException | XMLStreamException | RuntimeException exception) {
            throw invalid();
        }
    }

    private String utf8(byte[] bytes) throws IOException {
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private String pdf(byte[] bytes) throws IOException {
        if (bytes.length < 5 || !new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw invalid();
        }
        try (var pdf = Loader.loadPDF(bytes)) {
            if (pdf.isEncrypted() || !pdf.getCurrentAccessPermission().canExtractContent()) {
                throw invalid();
            }
            if (pdf.getNumberOfPages() > MAX_PDF_PAGES) {
                throw tooLarge();
            }
            var out = new TextBuffer();
            var stripper = new PDFTextStripper();
            stripper.setLineSeparator("\n");
            stripper.writeText(pdf, out);
            String text = out.toString();
            if (text.isBlank() && !ocrExecutable.isEmpty()) {
                return ScanRecognition.read(pdf, ocrExecutable);
            }
            return text;
        }
    }

    private String doc(byte[] bytes) throws IOException {
        try (var doc = new HWPFDocument(new ByteArrayInputStream(bytes))) {
            if (doc.characterLength() > MAX_TEXT) {
                throw tooLarge();
            }
            return Range.stripFields(doc.getRange().text()).replace('\r', '\n').replace('\u0007', '\t');
        }
    }

    // Stream the archive without following package relationships, resolving paths or extracting files.
    private String docx(byte[] bytes) throws IOException, XMLStreamException {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int entries = 0;
            int expanded = 0;
            byte[] buffer = new byte[8192];
            ByteArrayOutputStream document = null;
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++entries > 2048) {
                    throw tooLarge();
                }
                boolean body = "word/document.xml".equals(entry.getName());
                if (body) {
                    if (document != null) {
                        throw invalid();
                    }
                    document = new ByteArrayOutputStream();
                }
                for (int count; (count = zip.read(buffer)) != -1;) {
                    expanded += count;
                    if (expanded > MAX_EXPANDED_ARCHIVE || body && document.size() + count > MAX_WORD_XML) {
                        throw tooLarge();
                    }
                    if (body) {
                        document.write(buffer, 0, count);
                    }
                }
            }
            if (document == null) {
                throw invalid();
            }
            return wordXml(document.toByteArray());
        }
    }

    private String wordXml(byte[] xml) throws XMLStreamException, IOException {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        var reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        var out = new TextBuffer();
        int depth = 0;
        int body = 0;
        int text = 0;
        try {
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) {
                    throw invalid();
                }
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (++depth > 128) {
                        throw tooLarge();
                    }
                    String name = reader.getLocalName();
                    boolean word = reader.getNamespaceURI() != null && WORD_NAMESPACES.contains(reader.getNamespaceURI());
                    if (depth == 1 && (!word || !"document".equals(name))) {
                        throw invalid();
                    }
                    if (word && depth == 2 && name.equals("body")) {
                        body = depth;
                    }
                    if (word && body > 0) {
                        switch (name) {
                            case "t" -> text = depth;
                            case "tab" -> out.write('\t');
                            case "br", "cr" -> out.write('\n');
                        }
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    if (depth == text) {
                        text = 0;
                    }
                    if (depth == body) {
                        body = 0;
                    }
                    if (body > 0 && reader.getLocalName().equals("p")) {
                        out.write('\n');
                    }
                    depth--;
                } else if (depth == text && text > 0 && reader.hasText()) {
                    out.write(reader.getTextCharacters(), reader.getTextStart(), reader.getTextLength());
                }
            }
            return out.toString();
        } finally {
            reader.close();
        }
    }

    private static class TextBuffer extends Writer {
        private final StringBuilder text = new StringBuilder();

        @Override
        public void write(char[] buffer, int offset, int length) {
            if (length > MAX_TEXT - text.length()) {
                throw tooLarge();
            }
            text.append(buffer, offset, length);
        }

        @Override public void close() {}
        @Override public void flush() {}
        @Override public String toString() { return text.toString(); }
    }

    static ApiException tooLarge() {
        return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "KNOWLEDGE_FILE_TOO_LARGE",
                "The uploaded file exceeds the file, expansion, page or text limit.");
    }

    static ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_KNOWLEDGE_FILE",
                "The file is malformed, protected, empty or has no extractable text.");
    }
}
