package com.rowad.documents;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Same-origin authenticated PDFs, never public static files. */
@RestController
@RequestMapping("/api/v1")
public class DocumentPdfController {
    private final DocumentQueryService documents;
    private final CurrentPaymentStatusPdf statusPdf;
    private final TaxInvoicePreviewService taxInvoices;

    public DocumentPdfController(DocumentQueryService documents, CurrentPaymentStatusPdf statusPdf,
            TaxInvoicePreviewService taxInvoices) {
        this.documents = documents;
        this.statusPdf = statusPdf;
        this.taxInvoices = taxInvoices;
    }

    @GetMapping(value = "/invoices/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> invoice(@PathVariable UUID id) {
        var file = documents.invoice(id);
        return pdf(file, file.bytes(), file.number());
    }

    @GetMapping(value = "/receipts/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> receipt(@PathVariable UUID id) {
        var file = documents.receipt(id);
        byte[] pdf = (TaxInvoicePreviewTemplateV1.VERSION.equals(file.templateVersion())
                || TaxInvoicePreviewTemplateV2.VERSION.equals(file.templateVersion())
                || "tax-invoice-preview-v3".equals(file.templateVersion())
                || "installment-receipt-v1".equals(file.templateVersion()))
                ? file.bytes() : taxInvoices.renderLegacy(id);
        return pdf(file, pdf, "installment-receipt-v1".equals(file.templateVersion())
                ? file.number() : "TI-" + file.orderNumber());
    }

    private ResponseEntity<byte[]> pdf(DocumentQueryService.PdfFile file,
            byte[] storedOrRendered, String filename) {
        if (!file.number().matches("[IR]-[0-9]{8}")
                || !filename.matches("(?:[IR]|TI)-[0-9]{8}")) {
            throw new IllegalStateException("Invalid persisted document number");
        }
        byte[] bytes = statusPdf.stamp(storedOrRendered, file.paymentStatus());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(bytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + filename + ".pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Referrer-Policy", "no-referrer")
                .body(bytes);
    }
}
