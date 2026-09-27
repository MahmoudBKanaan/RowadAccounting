package com.rowad.documents;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import javax.imageio.ImageIO;

/** Plain Arabic invoice text, reduced to a labelled summary when a scan would be too dense. */
final class TaxInvoicePreviewQr {
    private static final int IMAGE_SIZE = 640;
    // At 56 mm on paper this keeps each printed module near or above 0.55 mm.
    private static final int MAX_PRINTED_MODULES = 97;
    private static final Map<EncodeHintType, Object> HINTS = Map.of(
            EncodeHintType.CHARACTER_SET, "UTF-8",
            EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN, 4);

    record Code(String text, String image, boolean complete) {}

    private TaxInvoicePreviewQr() {}

    static Code create(ReceiptSnapshotFactory.Input input) {
        String full = TaxInvoiceText.render(input, null);
        String withLines = TaxInvoiceText.summary(input, true);
        String compactThree = TaxInvoiceText.compactSummary(input, 3);
        String compactTwo = TaxInvoiceText.compactSummary(input, 2);
        String compactOne = TaxInvoiceText.compactSummary(input, 1);
        String summary = TaxInvoiceText.summary(input, false);
        String essential = TaxInvoiceText.essentialSummary(input);
        String minimum = TaxInvoiceText.minimum(input);
        for (String candidate : new String[] {full, withLines, compactThree,
                compactTwo, compactOne, summary, essential, minimum}) {
            if (fits(candidate)) return new Code(candidate, image(candidate), candidate.equals(full));
        }
        throw new IllegalStateException("Invoice summary is too large for a readable QR");
    }

    private static boolean fits(String text) {
        try {
            return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
                    HINTS).getWidth() <= MAX_PRINTED_MODULES;
        } catch (WriterException tooLarge) {
            return false;
        }
    }

    private static String image(String text) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE,
                    IMAGE_SIZE, IMAGE_SIZE, HINTS);
            BufferedImage image = new BufferedImage(matrix.getWidth(), matrix.getHeight(),
                    BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < matrix.getHeight(); y++) {
                for (int x = 0; x < matrix.getWidth(); x++) {
                    image.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xffffff);
                }
            }
            try (var output = new ByteArrayOutputStream()) {
                if (!ImageIO.write(image, "png", output)) {
                    throw new IllegalStateException("PNG encoder unavailable");
                }
                return "data:image/png;base64,"
                        + Base64.getEncoder().encodeToString(output.toByteArray());
            }
        } catch (WriterException | IOException failure) {
            throw new IllegalStateException("Unable to create invoice QR", failure);
        }
    }
}
