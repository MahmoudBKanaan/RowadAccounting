package com.rowad.documents;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TaxInvoicePreviewQrTest {
    @Test void scanDisplaysReadableInvoiceInformationAndLongInvoicesUseLabelledSummary()
            throws Exception {
        for (int count : new int[] {1, 80}) {
            var order = InvoiceTemplateV2Test.fixtureOrder(count);
            var company = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                    "312329387200003", "الرياض", null, null, null, "SAR", "Asia/Riyadh",
                    null, null, 1);
            var input = new ReceiptSnapshotFactory.Input(company, order, null,
                    UUID.randomUUID(), UUID.randomUUID(), "أمين الصندوق", "R-00000042",
                    Instant.parse("2026-09-27T12:34:56Z"), null, null,
                    order.netAmount(), order.vatAmount(), order.grossTotal());
            var code = TaxInvoicePreviewQr.create(input);
            assertEquals(code.text(), scan(code.image()));
            assertTrue(code.text().contains("TI-00000042"));
            assertTrue(code.text().contains("شركة رواد للطباعة"));
            assertTrue(code.text().contains("312329387200003"));
            assertTrue(code.text().contains(order.grossTotal().asJson()));
            assertTrue(code.text().contains(order.vatAmount().asJson()));
            assertTrue(code.text().contains("2026/09/27"));
            assertFalse(code.text().startsWith("AQ"), "Scanners should show text, not Base64 TLV");
            if (count == 1) {
                assertTrue(code.text().contains("لوحة إعلانية تجريبية طويلة الوصف 1"),
                        "A short invoice should include its item in the QR text");
            }
            if (count == 80) {
                assertFalse(code.complete());
                assertTrue(code.text().startsWith("ملخص"));
                assertTrue(code.text().contains("عدد البنود: 80"));
                assertTrue(code.text().contains("عميل الاختبار"));
                assertTrue(code.text().contains("0512345678"));
            }
            String full = TaxInvoiceText.render(input, null);
            assertTrue(full.contains(count + ". لوحة إعلانية تجريبية طويلة الوصف " + count));
            assertTrue(full.contains("جوال المشتري: 0512345678"));
            assertTrue(full.contains("الخصم: 0.00 ر.س"));
        }
    }

    @Test void unusuallyLongSellerNameStillProducesScannableEssentialSummary()
            throws Exception {
        var order = InvoiceTemplateV2Test.fixtureOrder(1);
        var company = new CompanySnapshotInput("شركة " + "رواد ".repeat(100), "1009047542",
                "312329387200003", "الرياض", null, null, null, "SAR", "Asia/Riyadh",
                null, null, 1);
        var input = new ReceiptSnapshotFactory.Input(company, order, null,
                UUID.randomUUID(), UUID.randomUUID(), "أمين الصندوق", "R-00000042",
                Instant.parse("2026-09-27T12:34:56Z"), null, null,
                order.netAmount(), order.vatAmount(), order.grossTotal());
        var code = TaxInvoicePreviewQr.create(input);
        assertEquals(code.text(), scan(code.image()));
        assertTrue(code.text().contains("TI-00000042"));
        assertTrue(code.text().contains(order.grossTotal().asJson()));
    }

    private static String scan(String dataUrl) throws Exception {
        assertTrue(dataUrl.startsWith("data:image/png;base64,"));
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(
                dataUrl.substring("data:image/png;base64,".length()))));
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0,
                image.getWidth());
        var bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(
                image.getWidth(), image.getHeight(), pixels)));
        return new QRCodeReader().decode(bitmap).getText();
    }
}
