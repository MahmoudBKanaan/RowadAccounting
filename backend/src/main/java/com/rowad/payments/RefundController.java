package com.rowad.payments;

import com.rowad.shared.commands.CommandResult;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
public final class RefundController {
    private final RefundService refunds;

    public RefundController(RefundService refunds) { this.refunds = refunds; }

    @PostMapping("/{id}/refund")
    public ResponseEntity<String> confirm(@PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody(required = false) RefundRequest request) {
        CommandResult result = refunds.confirm(id, request == null ? null : request.note(), key);
        return ResponseEntity.status(result.statusCode())
                .header(HttpHeaders.LOCATION, result.location())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(result.bodyJson());
    }
}
