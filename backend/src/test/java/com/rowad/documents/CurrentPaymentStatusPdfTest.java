package com.rowad.documents;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CurrentPaymentStatusPdfTest {
    @Test void stampsCurrentArabicStatusOnEveryPageWithoutChangingTheStoredPdf()
            throws Exception {
        byte[] stored = blankPdf(2);
        byte[] unchanged = Arrays.copyOf(stored, stored.length);
        var printer = new CurrentPaymentStatusPdf();
        for (var sample : new Object[][] {
                {"PENDING_PAYMENT", new Color(255, 244, 206)},
                {"PAID", new Color(230, 246, 239)},
                {"REFUNDED", new Color(255, 243, 244)} }) {
            byte[] printed = printer.stamp(stored, (String) sample[0]);
            assertFalse(Arrays.equals(stored, printed));
            try (PDDocument pdf = Loader.loadPDF(printed)) {
                assertEquals(2, pdf.getNumberOfPages());
                for (int page = 0; page < 2; page++) {
                    BufferedImage image = new PDFRenderer(pdf).renderImage(page);
                    Color pixel = new Color(image.getRGB(image.getWidth() - 32 - 200 + 25,
                            image.getHeight() - 17 - 28 + 14));
                    Color expected = (Color) sample[1];
                    assertTrue(Math.abs(pixel.getRed() - expected.getRed()) < 6
                            && Math.abs(pixel.getGreen() - expected.getGreen()) < 6
                            && Math.abs(pixel.getBlue() - expected.getBlue()) < 6,
                            "Current status badge must be visible on each printed page");
                    int textPixels = 0;
                    for (int y = image.getHeight() - 17 - 28 + 3;
                            y < image.getHeight() - 17 - 3; y++) {
                        for (int x = image.getWidth() - 32 - 200 + 20;
                                x < image.getWidth() - 32 - 20; x++) {
                            Color color = new Color(image.getRGB(x, y));
                            if (color.getRed() < 180 && color.getGreen() < 150
                                    && color.getBlue() < 150) textPixels++;
                        }
                    }
                    assertTrue(textPixels > 30, "Arabic payment status must be legible");
                }
            }
        }
        assertArrayEquals(unchanged, stored);
        assertEquals("حالة السداد الحالية: بانتظار السداد",
                CurrentPaymentStatusPdf.label("PENDING_PAYMENT"));
        assertEquals("حالة السداد الحالية: مدفوع", CurrentPaymentStatusPdf.label("PAID"));
        assertEquals("حالة السداد الحالية: مسترد", CurrentPaymentStatusPdf.label("REFUNDED"));
        assertThrows(IllegalArgumentException.class,
                () -> printer.stamp(stored, "UNKNOWN"));
    }

    static byte[] blankPdf(int pages) throws Exception {
        try (PDDocument pdf = new PDDocument();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int index = 0; index < pages; index++) pdf.addPage(new PDPage(PDRectangle.A4));
            pdf.save(output);
            return output.toByteArray();
        }
    }
}
