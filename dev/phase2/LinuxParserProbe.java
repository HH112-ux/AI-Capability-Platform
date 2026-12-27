package io.github.hh112ux.platform.knowledge.ingest;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import io.github.hh112ux.platform.common.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;

public class LinuxParserProbe {
    public static void main(String[] args) throws Exception {
        if (!"Linux".equals(System.getProperty("os.name"))) throw new AssertionError();
        var parser = new IsolatedFileParser(new ParserProperties("", Duration.ofSeconds(30), 1, 192),
                new SimpleMeterRegistry());
        try (var pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                var raster = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_GRAY);
                stream.drawImage(LosslessFactory.createFromImage(pdf, raster), 0, 0);
            }
            pdf.save(bytes);
            expect(parser, bytes.toByteArray(), "INVALID_KNOWLEDGE_FILE");
            parser.configureOcr("/nonexistent/vision");
            expect(parser, bytes.toByteArray(), "PARSER_UNAVAILABLE");
            String text = "普通文本 still works";
            if (!text.equals(parser.parseDocument("text.txt", text.getBytes(StandardCharsets.UTF_8)).text())) {
                throw new AssertionError();
            }
            System.out.println("Linux text PASS");
        }
    }

    private static void expect(IsolatedFileParser parser, byte[] file, String code) {
        try {
            parser.parseDocument("image.pdf", file);
            throw new AssertionError("Unexpected OCR success");
        } catch (ApiException ex) {
            if (!code.equals(ex.code())) throw ex;
            System.out.println("Linux image PASS " + code);
        }
    }
}
