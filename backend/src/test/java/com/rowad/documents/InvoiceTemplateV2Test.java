package com.rowad.documents;

import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InvoiceTemplateV2Test {
    private static final Instant ISSUE = Instant.parse("2026-09-22T09:30:00Z");

    @Test void singleAndMultiPageFixturesHaveRequiredArabicDetailsAndRetainedAssets()
            throws Exception {
        for (int count : new int[] {1, 80}) {
            DocumentSnapshot snapshot = sampleSnapshot(count);
            String html = snapshot.html();
            assertEquals("invoice-v2", snapshot.templateVersion());
            assertTrue(html.contains("<h1>فاتورة</h1>"));
            assertTrue(html.contains("1009047542"));
            assertTrue(html.contains("312329387200003"));
            assertTrue(html.contains("صاحية اللبن"));
            assertTrue(html.contains("I-00000042"));
            assertTrue(html.contains("<div class=\"summary-identity\">فاتورة "));
            assertTrue(html.contains("00000042"));
            assertTrue(html.contains("عميل الاختبار"));
            assertTrue(html.contains("الوعاء الضريبي"));
            assertTrue(html.contains("ضريبة القيمة المضافة"));
            assertTrue(html.contains(InvoiceTemplateV2.LEGAL_FOOTER));
            assertTrue(html.contains("data:font/ttf;base64,"));
            assertTrue(html.contains("data:image/png;base64,"));
            assertTrue(html.contains("table-header-group"));
            assertTrue(html.contains("counter(page)"));
            assertEquals(count, html.split("<tr><td class=\"item-name\">", -1).length - 1);
            assertFalse(html.contains("<script>"));
            assertFalse(html.contains("http://"));
            assertFalse(html.contains("https://"));
            assertFalse(html.contains(">QR<"));
            assertFalse(html.contains("هيئة الزكاة"));
            String qaDir = System.getProperty("rowad.invoice.qa.dir");
            if (qaDir != null && !qaDir.isBlank()) {
                Path path = Path.of(qaDir).resolve(count == 1
                        ? "invoice-single-test-only.html" : "invoice-multipage-test-only.html");
                Files.createDirectories(path.getParent());
                Files.writeString(path, html, StandardCharsets.UTF_8);
            }
        }
        assertTrue(InvoiceTemplateV2.lowInkCss().contains("owner-approved monochrome"));
    }

    @Test void anonymousCustomerInvoiceOmitsEmptyBuyerRows() throws Exception {
        OrderDocumentInput saved = fixtureOrder(1);
        OrderDocumentInput anonymous = new OrderDocumentInput(saved.orderId(),
                saved.orderNumber(), saved.creatorDisplayName(), saved.createdAt(),
                null, null, null, null, saved.lines(), saved.totalBeforeDiscount(),
                saved.discountAmount(), saved.netAmount(), saved.vatAmount(),
                saved.grossTotal());
        LogoSnapshotInput logo = syntheticTestLogo();
        CompanySnapshotInput company = new CompanySnapshotInput("شركة رواد للطباعة",
                "1009047542", "312329387200003", "الرياض", null, null, null,
                "SAR", "Asia/Riyadh", logo.id(), logo.version(), 1);
        String html = InvoiceTemplateV2.render(company, anonymous, logo,
                "I-00000043", ISSUE, "أمين الاختبار");
        assertTrue(html.contains("<b>نوع المشتري</b><span>عميل"));
        assertFalse(html.contains("<b>الاسم</b>"));
        assertFalse(html.contains("<b>الجوال</b>"));
        assertFalse(html.contains("<b>الرقم الضريبي</b>"));
    }

    @Test void quotationUsesSavedOrderNumberAndNeverMentionsPaymentStatus() throws Exception {
        LogoSnapshotInput logo = syntheticTestLogo();
        CompanySnapshotInput company = new CompanySnapshotInput("شركة رواد للطباعة",
                "1009047542", "312329387200003", "الرياض", null, null, null,
                "SAR", "Asia/Riyadh", logo.id(), logo.version(), 1);
        String html = InvoiceTemplateV2.renderQuotation(company, fixtureOrder(2), logo);
        assertTrue(html.contains("<h1>عرض سعر</h1>"));
        assertTrue(html.contains("Q-00000042"));
        assertTrue(html.contains("عرض سعر غير ضريبي"));
        assertEquals(2, html.split("<tr><td class=\"item-name\">", -1).length - 1);
        assertFalse(html.contains("<h1>فاتورة</h1>"));
        assertFalse(html.contains("حالة السداد"));
        assertFalse(html.contains("مدفوع"));
    }

    static OrderDocumentInput fixtureOrder(int count) {
        var gross = money("115.00");
        var zero = money("0.00");
        var net = money("100.00");
        var vat = money("15.00");
        List<OrderDocumentInput.Line> lines = new ArrayList<>();
        for (int index = 1; index <= count; index++) {
            lines.add(new OrderDocumentInput.Line(index, UUID.randomUUID(), "PRINTING",
                    "طباعة", "PRODUCT", "لوحة إعلانية تجريبية طويلة الوصف " + index,
                    "قطعة", new QuantityAmount(new BigDecimal("1.000")),
                    "ملاحظة اختبارية طويلة للتأكد من التفاف النص العربي داخل الخلية وعدم قص الصف",
                    gross, gross, gross, zero, net, vat, gross, 15));
        }
        MoneyAmount totalGross = money(new BigDecimal("115.00").multiply(BigDecimal.valueOf(count)));
        MoneyAmount totalNet = money(new BigDecimal("100.00").multiply(BigDecimal.valueOf(count)));
        MoneyAmount totalVat = money(new BigDecimal("15.00").multiply(BigDecimal.valueOf(count)));
        return new OrderDocumentInput(UUID.randomUUID(), "00000042", "منشئ تجريبي", ISSUE,
                "عميل الاختبار", "0512345678", "123456789012345", "عنوان العميل التجريبي",
                lines, totalGross, zero, totalNet, totalVat, totalGross);
    }

    private static MoneyAmount money(String text) { return money(new BigDecimal(text)); }
    private static MoneyAmount money(BigDecimal value) { return new MoneyAmount(value); }

    static DocumentSnapshot sampleSnapshot(int count) throws Exception {
        LogoSnapshotInput testOnlyLogo = syntheticTestLogo();
        CompanySnapshotInput company = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                "312329387200003", "صاحية اللبن", null, null, null, "SAR", "Asia/Riyadh",
                testOnlyLogo.id(), testOnlyLogo.version(), 1);
        return new InvoiceSnapshotFactory().create(new InvoiceSnapshotFactory.Input(company,
                fixtureOrder(count), testOnlyLogo, UUID.randomUUID(), "أمين الاختبار",
                "I-00000042", ISSUE));
    }

    static LogoSnapshotInput syntheticTestLogo() throws Exception {
        BufferedImage image = new BufferedImage(240, 120, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 240, 120);
            graphics.setColor(new Color(35, 31, 77));
            graphics.fillRect(8, 8, 224, 104);
        } finally { graphics.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", output));
        byte[] bytes = output.toByteArray();
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        return new LogoSnapshotInput(UUID.randomUUID(), 1, sha, bytes);
    }
}
