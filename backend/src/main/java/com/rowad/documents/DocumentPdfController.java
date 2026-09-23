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

    public DocumentPdfController(DocumentQueryService documents) { this.documents = documents; }

    @GetMapping(value = "/invoices/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> invoice(@PathVariable UUID id) {
        return pdf(documents.invoice(id));
    }

    @GetMapping(value = "/receipts/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> receipt(@PathVariable UUID id) {
        return pdf(documents.receipt(id));
    }

    private static ResponseEntity<byte[]> pdf(DocumentQueryService.PdfFile file) {
        if (!file.number().matches("[IR]-[0-9]{8}")) {
            throw new IllegalStateException("Invalid persisted document number");
        }
        byte[] bytes = file.bytes();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(bytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + file.number() + ".pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Referrer-Policy", "no-referrer")
                .body(bytes);
    }
}
