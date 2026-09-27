package com.rowad.documents;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TaxInvoicePreviewServiceTest {
    @Test void reconstructsAnOlderPaymentSnapshotWithoutChangingItsStoredDocument() {
        var order = InvoiceTemplateV2Test.fixtureOrder(2);
        var company = new CompanySnapshotInput("شركة رواد للطباعة", "1009047542",
                "312329387200003", "الرياض", null, null, null, "SAR", "Asia/Riyadh",
                null, null, 1);
        var source = new ReceiptSnapshotFactory.Input(company, order, null,
                UUID.randomUUID(), UUID.randomUUID(), "أمين الصندوق", "R-00000042",
                Instant.parse("2026-09-27T12:34:56Z"), null, null,
                order.netAmount(), order.vatAmount(), order.grossTotal());
        DocumentSnapshot generated = new ReceiptSnapshotFactory().create(source);
        DocumentSnapshot legacy = new DocumentSnapshot(generated.payload(),
                ReceiptTemplateV3.render(source), ReceiptTemplateV3.VERSION, null, null);
        var restored = new TaxInvoicePreviewService(null, null, null).input(legacy);
        String html = TaxInvoicePreviewTemplateV2.render(restored);
        assertTrue(html.contains("<h1>فاتورة ضريبية مبسطة</h1>"));
        assertTrue(html.contains("TI-00000042"));
        assertEquals(2, html.split("<tr><td class=\"item-name\">", -1).length - 1);
        assertEquals(source.paidGross(), restored.paidGross());
        assertEquals("receipt-v3", legacy.templateVersion());
        assertTrue(legacy.html().contains("<h1>إيصال</h1>"));
    }
}
