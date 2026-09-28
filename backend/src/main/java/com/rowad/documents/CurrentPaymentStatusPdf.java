package com.rowad.documents;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.springframework.stereotype.Component;

/** Adds the current order status to a print copy without changing the retained PDF. */
@Component
public final class CurrentPaymentStatusPdf {
    private static final int IMAGE_WIDTH = 1000;
    private static final int IMAGE_HEIGHT = 140;
    private static final float STAMP_WIDTH = 200;
    private static final float STAMP_HEIGHT = 28;
    private static final float RIGHT_MARGIN = 32;
    private static final float BOTTOM_MARGIN = 17;
    private static final Font FONT = loadFont();

    public byte[] stamp(byte[] storedPdf, String status) {
        String label = label(status);
        try (PDDocument document = Loader.loadPDF(storedPdf);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (document.getNumberOfPages() < 1) {
                throw new IllegalStateException("Stored document has no printable pages");
            }
            var badge = LosslessFactory.createFromImage(document, badge(label, status));
            for (var page : document.getPages()) {
                PDRectangle crop = page.getCropBox();
                if (crop.getWidth() < STAMP_WIDTH + RIGHT_MARGIN + 20
                        || crop.getHeight() < STAMP_HEIGHT + BOTTOM_MARGIN + 20) {
                    throw new IllegalStateException("Stored document page is too small for status");
                }
                float x = crop.getUpperRightX() - RIGHT_MARGIN - STAMP_WIDTH;
                float y = crop.getLowerLeftY() + BOTTOM_MARGIN;
                try (var stream = new PDPageContentStream(document, page,
                        PDPageContentStream.AppendMode.APPEND, true, true)) {
                    stream.drawImage(badge, x, y, STAMP_WIDTH, STAMP_HEIGHT);
                }
            }
            document.save(output);
            return output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("Unable to prepare payment status print copy", failure);
        }
    }

    static String label(String status) {
        return "حالة السداد الحالية: " + switch (status) {
            case "PENDING_PAYMENT" -> "بانتظار السداد";
            case "PARTIALLY_PAID" -> "مدفوع جزئياً";
            case "PAID" -> "مدفوع";
            case "REFUNDED" -> "مسترد";
            default -> throw new IllegalArgumentException("Unknown order payment status");
        };
    }

    private static BufferedImage badge(String label, String status) {
        BufferedImage image = new BufferedImage(IMAGE_WIDTH, IMAGE_HEIGHT,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(switch (status) {
                case "PENDING_PAYMENT" -> new Color(255, 244, 206);
                case "PARTIALLY_PAID" -> new Color(231, 240, 255);
                case "PAID" -> new Color(230, 246, 239);
                case "REFUNDED" -> new Color(255, 243, 244);
                default -> throw new IllegalArgumentException("Unknown order payment status");
            });
            graphics.fillRoundRect(0, 0, IMAGE_WIDTH, IMAGE_HEIGHT, 80, 80);
            graphics.setColor(switch (status) {
                case "PENDING_PAYMENT" -> new Color(119, 84, 13);
                case "PARTIALLY_PAID" -> new Color(30, 74, 130);
                case "PAID" -> new Color(23, 106, 74);
                case "REFUNDED" -> new Color(141, 38, 54);
                default -> throw new IllegalArgumentException("Unknown order payment status");
            });
            Font font = FONT.deriveFont(46f);
            TextLayout text = new TextLayout(label, font, graphics.getFontRenderContext());
            while (text.getAdvance() > IMAGE_WIDTH - 80 && font.getSize2D() > 28) {
                font = font.deriveFont(font.getSize2D() - 2);
                text = new TextLayout(label, font, graphics.getFontRenderContext());
            }
            float baseline = (IMAGE_HEIGHT + text.getAscent() - text.getDescent()) / 2;
            text.draw(graphics, (IMAGE_WIDTH - text.getAdvance()) / 2, baseline);
            return image;
        } finally {
            graphics.dispose();
        }
    }

    private static Font loadFont() {
        try (var font = CurrentPaymentStatusPdf.class.getResourceAsStream(
                "/documents/templates/v1/Almarai-Bold.ttf")) {
            if (font == null) throw new IllegalStateException("Missing retained Arabic font");
            return Font.createFont(Font.TRUETYPE_FONT, font);
        } catch (IOException | FontFormatException failure) {
            throw new IllegalStateException("Unable to load retained Arabic font", failure);
        }
    }
}
