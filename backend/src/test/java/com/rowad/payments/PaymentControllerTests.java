package com.rowad.payments;

import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.validation.ApiInputException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentControllerTests {
    @Test void rejectsEveryClientPaymentPayload() {
        PaymentService service = mock(PaymentService.class);
        PaymentController controller = new PaymentController(service);
        UUID orderId = UUID.randomUUID();

        ApiInputException failure = assertThrows(ApiInputException.class,
                () -> controller.confirm(orderId, "valid-payment-key",
                        "{\"amount\":\"1.00\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals("PAYMENT_BODY_NOT_ALLOWED", failure.code());
        verifyNoInteractions(service);
    }

    @Test void emptyRequestDelegatesOnlyOrderAndIdempotencyKey() {
        PaymentService service = mock(PaymentService.class);
        UUID orderId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        when(service.confirm(orderId, "valid-payment-key")).thenReturn(
                new CommandResult(200, paymentId, "/api/v1/orders/" + orderId,
                        "{\"id\":\"" + paymentId + "\"}"));

        var response = new PaymentController(service).confirm(
                orderId, "valid-payment-key", null);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verify(service).confirm(orderId, "valid-payment-key");
    }
}
