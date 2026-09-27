package com.rowad.documents;

import com.rowad.documents.render.LocalPdfRenderer;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.ReaderException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in native Chromium test; the ordinary clean test phase has no browser artifact yet. */
class LocalPdfRenderIntegrationTest {
    @Test
    @EnabledIfSystemProperty(named = "rowad.renderer.jar", matches = ".+")
    void rendersRetainedArabicInvoiceAndReceiptOfflineWithoutExternalFetches() throws Exception {
        Path jar = Path.of(System.getProperty("rowad.renderer.jar"));
        assertTrue(Files.isRegularFile(jar), "renderer JAR must be packaged first");
        try (LocalPdfRenderer renderer = new LocalPdfRenderer(jar.toString())) {
            var quotedOrder = InvoiceTemplateV2Test.fixtureOrder(2);
            var quoteCompany = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                    "312329387200003", "صاحية اللبن", null, null, null,
                    "SAR", "Asia/Riyadh", null, null, 1);
            byte[] quotation = renderer.renderReportHtml(InvoiceTemplateV2.renderQuotation(
                    quoteCompany, quotedOrder, null));
            assertTrue(quotation.length > 10_000);
            String qaPath = System.getProperty("rowad.renderer.qa.pdf");
            if (qaPath != null && !qaPath.isBlank()) {
                Path output = Path.of(qaPath).resolveSibling("quotation-test-only.pdf");
                Files.createDirectories(output.getParent());
                Files.write(output, quotation);
            }
            for (int count : new int[] {1, 100}) {
                DocumentSnapshot snapshot = InvoiceTemplateV2Test.sampleSnapshot(count);
                UUID documentId = UUID.randomUUID();
                LocalPdfRenderer.Result result = renderer.render(documentId, snapshot);
                assertEquals(documentId, result.documentId());
                assertEquals("invoice-v2", result.templateVersion());
                assertTrue(result.pdf().length > 10_000);
                assertEquals(64, result.sha256().length());
                String evidencePath = System.getProperty("rowad.renderer.qa.pdf");
                if (evidencePath != null && !evidencePath.isBlank()) {
                    Path output = Path.of(evidencePath);
                    if (count > 1) output = output.resolveSibling("invoice-100-lines-test-only.pdf");
                    Files.createDirectories(output.getParent());
                    Files.write(output, result.pdf());
                }
                String external = snapshot.html().replace("</body></html>",
                        "<img src=\"https://example.invalid/tracker.png\"></body></html>");
                DocumentSnapshot altered = new DocumentSnapshot(snapshot.payload(), external,
                        snapshot.templateVersion(), snapshot.logoAssetId(), snapshot.logoVersion());
                assertThrows(IllegalArgumentException.class,
                        () -> renderer.render(documentId, altered));
            }
            DocumentSnapshot receipt = InvoiceIT.sampleReceipt();
            UUID receiptId = UUID.randomUUID();
            LocalPdfRenderer.Result renderedReceipt = renderer.render(receiptId, receipt);
            assertEquals(receiptId, renderedReceipt.documentId());
            assertEquals("tax-invoice-preview-v2", renderedReceipt.templateVersion());
            assertTrue(renderedReceipt.pdf().length > 10_000);
            assertEquals(64, renderedReceipt.sha256().length());
            try (var printable = Loader.loadPDF(renderedReceipt.pdf())) {
                assertEquals(1, printable.getNumberOfPages(),
                        "A one-item invoice should keep the totals and QR on its first page");
            }
            byte[] paidPrint = new CurrentPaymentStatusPdf().stamp(renderedReceipt.pdf(), "PAID");
            assertFalse(Arrays.equals(paidPrint, renderedReceipt.pdf()));
            String evidencePath = System.getProperty("rowad.renderer.qa.pdf");
            if (evidencePath != null && !evidencePath.isBlank()) {
                Path output = Path.of(evidencePath).resolveSibling("receipt-test-only.pdf");
                Files.createDirectories(output.getParent());
                Files.write(output, renderedReceipt.pdf());
                Files.write(output.resolveSibling("tax-invoice-paid-test-only.pdf"), paidPrint);
                try (var printable = Loader.loadPDF(paidPrint)) {
                    ImageIO.write(new PDFRenderer(printable).renderImageWithDPI(0, 110),
                            "png", output.resolveSibling("tax-invoice-paid-page-1.png").toFile());
                }
            }
            assertTrue(scanPdfQr(paidPrint).contains("TI-00000042"),
                    "The QR must remain scannable in the actual printed PDF");
        }
    }

    private static String scanPdfQr(byte[] pdf) throws Exception {
        try (var printable = Loader.loadPDF(pdf)) {
            var renderer = new PDFRenderer(printable);
            for (int page = 0; page < printable.getNumberOfPages(); page++) {
                var image = renderer.renderImageWithDPI(page, 200);
                String decoded = scanImage(image);
                if (decoded != null) return decoded;
                int cropWidth = image.getWidth() * 2 / 3;
                int cropHeight = image.getHeight() * 2 / 3;
                for (int x : new int[] {0, image.getWidth() - cropWidth}) {
                    for (int y : new int[] {0, image.getHeight() - cropHeight}) {
                        decoded = scanImage(image.getSubimage(x, y, cropWidth, cropHeight));
                        if (decoded != null) return decoded;
                    }
                }
            }
        }
        throw new AssertionError("No scannable invoice QR on the paid PDF");
    }

    private static String scanImage(java.awt.image.BufferedImage image) {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(),
                null, 0, image.getWidth());
        var bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(
                image.getWidth(), image.getHeight(), pixels)));
        try {
            return new QRCodeReader().decode(bitmap).getText();
        } catch (ReaderException noQrInRegion) {
            return null;
        }
    }
}
