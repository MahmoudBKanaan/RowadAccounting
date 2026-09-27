package com.rowad.documents;

/** Text-QR tax-invoice preview. Stored PDFs from earlier template versions remain unchanged. */
final class TaxInvoicePreviewTemplateV2 {
    static final String VERSION = "tax-invoice-preview-v2";

    private TaxInvoicePreviewTemplateV2() {}

    static String render(ReceiptSnapshotFactory.Input input) {
        return InvoiceTemplateV2.renderTaxInvoice(input);
    }
}
