package com.rowad.documents;

import com.rowad.shared.commands.CommandResult;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
public class InvoiceIssueController {
    private final InvoiceService invoices;

    public InvoiceIssueController(InvoiceService invoices) { this.invoices = invoices; }

    @PostMapping("/{id}/invoice")
    public ResponseEntity<String> issue(@PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        CommandResult result = invoices.issue(id, key);
        return ResponseEntity.status(result.statusCode())
                .header(HttpHeaders.LOCATION, result.location())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(result.bodyJson());
    }
}
