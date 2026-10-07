package com.rowad.catalog;

import com.rowad.operations.BusinessRuleException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

/** Strict, bounded static PNG intake: no SVG, scripts, animation or trailing polyglot data. */
public final class SafeLogoPng {
    public static final int MAX_BYTES = 2_000_000;
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    // caBX contains C2PA provenance. Preserve it as opaque, bounded, CRC-checked
    // metadata; neither the validator nor document renderer interprets its contents.
    private static final Set<String> CHUNKS = Set.of("IHDR", "PLTE", "IDAT", "IEND",
            "tRNS", "sRGB", "gAMA", "pHYs", "caBX");

    private SafeLogoPng() {}

    public record Dimensions(int width, int height) {}

    public static Dimensions verify(byte[] bytes) {
        if (bytes == null || bytes.length < 57 || bytes.length > MAX_BYTES) {
            throw invalid("حجم الشعار غير صالح أو يتجاوز ٢ ميغابايت.");
        }
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (bytes[i] != SIGNATURE[i]) throw invalid("ملف الشعار ليس صورة PNG صالحة.");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        int position = SIGNATURE.length;
        int chunks = 0;
        int width = 0;
        int height = 0;
        boolean sawIdat = false;
        boolean sawEnd = false;
        while (position < bytes.length && !sawEnd) {
            if (bytes.length - position < 12 || ++chunks > 256) throw invalid("بنية الشعار غير صالحة.");
            long length = Integer.toUnsignedLong(buffer.getInt(position));
            if (length > MAX_BYTES || length > bytes.length - position - 12) {
                throw invalid("بنية الشعار غير صالحة.");
            }
            String type = new String(bytes, position + 4, 4, StandardCharsets.US_ASCII);
            if (!CHUNKS.contains(type) || (chunks == 1 && !"IHDR".equals(type))
                    || (chunks > 1 && "IHDR".equals(type))) {
                throw invalid("الشعار يحتوي نوع بيانات غير مسموح.");
            }
            CRC32 crc = new CRC32();
            crc.update(bytes, position + 4, (int) length + 4);
            int expectedCrc = buffer.getInt(position + 8 + (int) length);
            if ((int) crc.getValue() != expectedCrc) throw invalid("فشل فحص سلامة صورة الشعار.");
            if ("IHDR".equals(type)) {
                if (length != 13) throw invalid("رأس صورة الشعار غير صالح.");
                width = buffer.getInt(position + 8);
                height = buffer.getInt(position + 12);
                int bitDepth = Byte.toUnsignedInt(bytes[position + 16]);
                int colorType = Byte.toUnsignedInt(bytes[position + 17]);
                if (width < 32 || height < 32 || width > 4096 || height > 4096
                        || (long) width * height > 16_000_000 || bitDepth != 8
                        || !Set.of(2, 3, 6).contains(colorType)
                        || bytes[position + 18] != 0 || bytes[position + 19] != 0
                        || bytes[position + 20] != 0) {
                    throw invalid("أبعاد الشعار أو ترميز PNG غير مدعومين.");
                }
            }
            if ("IDAT".equals(type)) sawIdat = true;
            if ("IEND".equals(type)) {
                if (length != 0 || !sawIdat) throw invalid("نهاية صورة الشعار غير صالحة.");
                sawEnd = true;
            }
            position += 12 + (int) length;
        }
        if (!sawEnd || position != bytes.length) {
            throw invalid("يحتوي الشعار على بيانات زائدة أو غير مكتملة.");
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() != width || image.getHeight() != height) {
                throw invalid("تعذر قراءة صورة الشعار بشكل آمن.");
            }
        } catch (IOException ex) {
            throw invalid("تعذر قراءة صورة الشعار بشكل آمن.");
        }
        return new Dimensions(width, height);
    }

    private static BusinessRuleException invalid(String message) {
        return BusinessRuleException.invalidInput("LOGO_PNG_INVALID", message);
    }
}
