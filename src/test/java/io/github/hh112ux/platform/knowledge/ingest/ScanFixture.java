package io.github.hh112ux.platform.knowledge.ingest;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;

final class ScanFixture {
    static final String FIRST = "Refund period is fourteen days";
    static final String LAST = "Warranty expires in December";

    static byte[] pdf(String... labels) throws IOException {
        try (var pdf = new PDDocument()) {
            for (String label : labels) {
                var page = new PDPage(new PDRectangle(600, 240));
                pdf.addPage(page);
                var image = new BufferedImage(1200, 480, BufferedImage.TYPE_INT_RGB);
                var graphics = image.createGraphics();
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, 1200, 480);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 56));
                graphics.setColor(Color.BLACK);
                graphics.drawString(label, 60, 220);
                graphics.dispose();
                try (var stream = new PDPageContentStream(pdf, page)) {
                    stream.drawImage(LosslessFactory.createFromImage(pdf, image), 0, 0, 600, 240);
                }
            }
            var out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }
}
