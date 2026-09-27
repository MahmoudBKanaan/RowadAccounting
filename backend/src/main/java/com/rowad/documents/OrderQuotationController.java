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

/** Authenticated quotation download; printing has no financial side effects. */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderQuotationController {
    private final OrderQuotationService quotations;

    public OrderQuotationController(OrderQuotationService quotations) {
        this.quotations = quotations;
    }

    @GetMapping(value = "/{id}/quotation/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        var prepared = quotations.prepare(id);
        byte[] bytes = quotations.print(prepared);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF).contentLength(bytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + prepared.number() + ".pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Referrer-Policy", "no-referrer")
                .body(bytes);
    }
}
