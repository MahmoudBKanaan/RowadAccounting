package com.rowad.documents;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class DocumentRenderController {
    private final DocumentRenderService renders;

    public DocumentRenderController(DocumentRenderService renders) { this.renders = renders; }

    @GetMapping("/invoices/{id}/render")
    public ResponseEntity<DocumentRenderService.Status> invoice(@PathVariable UUID id) {
        return noStore(renders.status(DocumentRepository.Kind.INVOICE, id));
    }

    @PostMapping("/invoices/{id}/render-retry")
    public ResponseEntity<DocumentRenderService.Status> retryInvoice(@PathVariable UUID id) {
        return noStore(renders.retry(DocumentRepository.Kind.INVOICE, id));
    }

    @GetMapping("/receipts/{id}/render")
    public ResponseEntity<DocumentRenderService.Status> receipt(@PathVariable UUID id) {
        return noStore(renders.status(DocumentRepository.Kind.RECEIPT, id));
    }

    @PostMapping("/receipts/{id}/render-retry")
    public ResponseEntity<DocumentRenderService.Status> retryReceipt(@PathVariable UUID id) {
        return noStore(renders.retry(DocumentRepository.Kind.RECEIPT, id));
    }

    private static ResponseEntity<DocumentRenderService.Status> noStore(
            DocumentRenderService.Status status) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(status);
    }
}
