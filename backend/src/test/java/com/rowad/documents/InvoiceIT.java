package com.rowad.documents;

import com.rowad.documents.render.TrustedSnapshotHtmlPolicy;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Template and intake checks; payment creation itself belongs to Section 11. */
class InvoiceIT {
    private static final Instant CONFIRMED = Instant.parse("2026-09-22T10:30:00Z");

    @Test void oneAndHundredLineInvoicesRetainArabicAndRepeatIdentity() throws Exception {
        for (int lines : new int[] {1, 100}) {
            DocumentSnapshot invoice = InvoiceTemplateV2Test.sampleSnapshot(lines);
            assertEquals("invoice-v2", invoice.templateVersion());
            assertTrue(invoice.html().contains("<h1>فاتورة</h1>"));
            assertTrue(invoice.html().contains("table-header-group"));
            assertTrue(invoice.html().contains("repeat-identity"));
            assertEquals(lines, invoice.html().split("<tr><td class=\"item-name\">", -1).length - 1);
            assertTrue(invoice.html().contains("min-width: 35mm"));
            assertTrue(invoice.html().contains("max-height: 44mm"));
            assertTrue(invoice.html().contains("counter(page)"));
            assertTrue(invoice.html().contains(InvoiceTemplateV2.LEGAL_FOOTER));
            TrustedSnapshotHtmlPolicy.validate(UUID.randomUUID(), invoice);
        }
    }

    @Test void paymentCreatesItemizedTaxInvoicePreviewAndRetainsOptionalPriorReference()
            throws Exception {
        var order = InvoiceTemplateV2Test.fixtureOrder(1);
        var logo = InvoiceTemplateV2Test.syntheticTestLogo();
        var company = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                "312329387200003", "صاحية اللبن", null, null, null, "SAR", "Asia/Riyadh",
                logo.id(), logo.version(), 1);
        var paymentId = UUID.randomUUID();
        var cashier = UUID.randomUUID();
        var factory = new ReceiptSnapshotFactory();
        DocumentSnapshot beforeInvoice = factory.create(new ReceiptSnapshotFactory.Input(
                company, order, logo, paymentId, cashier, "أمين الصندوق", "R-00000042",
                CONFIRMED, null, null, order.netAmount(), order.vatAmount(), order.grossTotal()));
        assertEquals("tax-invoice-preview-v2", beforeInvoice.templateVersion());
        assertTrue(beforeInvoice.html().contains("<h1>فاتورة ضريبية مبسطة</h1>"));
        assertFalse(beforeInvoice.html().contains("سند قبض"));
        assertTrue(beforeInvoice.html().contains("<tr><td class=\"item-name\">"));
        assertTrue(beforeInvoice.html().contains("data:image/png;base64,"));
        assertTrue(beforeInvoice.html().contains("TI-00000042"));
        assertTrue(beforeInvoice.html().contains("00000042"));
        assertTrue(beforeInvoice.html().contains("أمين الصندوق"));
        assertTrue(beforeInvoice.html().contains("عميل الاختبار"));
        assertTrue(beforeInvoice.html().contains("115.00"));
        assertTrue(beforeInvoice.html().contains("100.00"));
        assertTrue(beforeInvoice.html().contains("15.00"));
        assertTrue(beforeInvoice.html().contains("min-width: 35mm"));
        assertTrue(beforeInvoice.html().contains("counter(page)"));
        assertFalse(beforeInvoice.html().contains("حالة السداد"));
        assertNull(beforeInvoice.payload().get("invoiceIdAtPayment"));
        assertEquals("115.00", beforeInvoice.payload().get("paidGross"));
        TrustedSnapshotHtmlPolicy.validate(UUID.randomUUID(), beforeInvoice);

        UUID existingInvoice = UUID.randomUUID();
        DocumentSnapshot afterInvoice = factory.create(new ReceiptSnapshotFactory.Input(
                company, order, logo, UUID.randomUUID(), cashier, "أمين الصندوق",
                "R-00000043", CONFIRMED, existingInvoice, "I-00000017",
                order.netAmount(), order.vatAmount(), order.grossTotal()));
        assertEquals(existingInvoice.toString(), afterInvoice.payload().get("invoiceIdAtPayment"));
        assertFalse(beforeInvoice.html().contains("I-00000017"));
        TrustedSnapshotHtmlPolicy.validate(UUID.randomUUID(), afterInvoice);
    }

    static DocumentSnapshot sampleReceipt() throws Exception {
        var order = InvoiceTemplateV2Test.fixtureOrder(1);
        var logo = InvoiceTemplateV2Test.syntheticTestLogo();
        var company = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                "312329387200003", "صاحية اللبن", null, null, null, "SAR", "Asia/Riyadh",
                logo.id(), logo.version(), 1);
        return new ReceiptSnapshotFactory().create(new ReceiptSnapshotFactory.Input(
                company, order, logo, UUID.randomUUID(), UUID.randomUUID(), "أمين الصندوق",
                "R-00000042", CONFIRMED, null, null,
                order.netAmount(), order.vatAmount(), order.grossTotal()));
    }

    @Test void companyBillingUsesStandardTaxInvoicePreviewHeading() throws Exception {
        var saved = InvoiceTemplateV2Test.fixtureOrder(1);
        var companyOrder = new OrderDocumentInput(saved.orderId(), saved.orderNumber(),
                saved.creatorDisplayName(), saved.createdAt(), saved.customerName(),
                saved.customerPhone(), saved.buyerVatNumber(), saved.buyerAddress(),
                saved.lines(), saved.totalBeforeDiscount(), saved.discountAmount(),
                saved.netAmount(), saved.vatAmount(), saved.grossTotal(),
                "COMPANY", "CR", "1009047542");
        var supplier = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                "312329387200003", "صاحية اللبن", null, null, null,
                "SAR", "Asia/Riyadh", null, null, 1);
        var preview = new ReceiptSnapshotFactory().create(new ReceiptSnapshotFactory.Input(
                supplier, companyOrder, null, UUID.randomUUID(), UUID.randomUUID(),
                "أمين الصندوق", "R-00000042", CONFIRMED, null, null,
                saved.netAmount(), saved.vatAmount(), saved.grossTotal()));
        assertTrue(preview.html().contains("<h1>فاتورة ضريبية</h1>"));
        assertFalse(preview.html().contains("<h1>فاتورة ضريبية مبسطة</h1>"));
        assertTrue(preview.html().contains("<b>الرقم الضريبي</b>"));
        TrustedSnapshotHtmlPolicy.validate(UUID.randomUUID(), preview);
    }
}
