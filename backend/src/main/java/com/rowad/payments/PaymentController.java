package com.rowad.payments;

import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.validation.ApiInputException;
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
public final class PaymentController {
    private final PaymentService payments;

    public PaymentController(PaymentService payments) { this.payments = payments; }

    public record PaymentRequest(MoneyAmount amount) {}

    @PostMapping("/{id}/payment")
    public ResponseEntity<String> confirm(@PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) PaymentRequest body) {
        if (body != null && body.amount() == null) {
            throw ApiInputException.invalid("PAYMENT_AMOUNT_REQUIRED",
                    "أدخل المبلغ المستلم لتسجيل دفعة جزئية.");
        }
        CommandResult result = payments.confirm(id, body == null ? null : body.amount(), key);
        return ResponseEntity.status(result.statusCode())
                .header(HttpHeaders.LOCATION, result.location())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(result.bodyJson());
    }
}
