package io.github.hh112ux.platform.knowledge.ingest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import io.github.hh112ux.platform.common.ApiException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

/** Runs only inside the bounded parser JVM, under the file's existing deadline. */
final class ScanRecognition {
    private static final int MAX_EDGE = 3000;
    private static final int MAX_PAGE_BYTES = 256 * 1024;

    private ScanRecognition() {}

    static String read(PDDocument pdf, String executable) throws IOException {
        var renderer = new PDFRenderer(pdf);
        renderer.setSubsamplingAllowed(true);
        var text = new StringBuilder();
        for (int i = 0; i < pdf.getNumberOfPages(); i++) {
            var box = pdf.getPage(i).getCropBox();
            float scale = Math.min(2.5f, MAX_EDGE / Math.max(box.getWidth(), box.getHeight()));
            if (!(box.getWidth() * scale >= 1 && box.getHeight() * scale >= 1)) {
                throw KnowledgeFileParser.invalid();
            }
            var image = renderer.renderImage(i, scale, ImageType.GRAY);
            try {
                String page = recognize(image, executable);
                if (text.length() + page.length() + 1 > KnowledgeFileParser.MAX_TEXT) {
                    throw KnowledgeFileParser.tooLarge();
                }
                // A form feed ends every physical page, including empty and final pages.
                text.append(page).append('\f');
            } finally {
                image.flush();
            }
        }
        return text.toString();
    }

    private static String recognize(java.awt.image.BufferedImage image, String executable) {
        var command = new ProcessBuilder(executable).redirectError(ProcessBuilder.Redirect.DISCARD);
        command.environment().clear();
        try {
            Process process = command.start();
            try {
                try (var pipe = process.getOutputStream();
                     var png = new MemoryCacheImageOutputStream(pipe)) {
                    if (!ImageIO.write(image, "png", png)) throw new IOException();
                }
                try (var response = process.getInputStream()) {
                    byte[] bytes = response.readNBytes(MAX_PAGE_BYTES + 1);
                    if (bytes.length > MAX_PAGE_BYTES) throw KnowledgeFileParser.tooLarge();
                    if (process.waitFor() != 0) throw new IOException();
                    String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                    if (text.indexOf(0) >= 0 || text.indexOf('\f') >= 0) throw new IOException();
                    return text.strip();
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw ApiException.unavailable("PARSER_UNAVAILABLE", "Offline recognition failed.");
        }
    }
}
