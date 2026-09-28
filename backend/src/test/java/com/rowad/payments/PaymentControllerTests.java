package com.rowad.payments;

import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.validation.ApiInputException;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentControllerTests {
    @Test void rejectsPayloadWithoutAnAmount() {
        PaymentService service = mock(PaymentService.class);
        PaymentController controller = new PaymentController(service);
        UUID orderId = UUID.randomUUID();

        ApiInputException failure = assertThrows(ApiInputException.class,
                () -> controller.confirm(orderId, "valid-payment-key",
                        new PaymentController.PaymentRequest(null)));
        assertEquals("PAYMENT_AMOUNT_REQUIRED", failure.code());
        verifyNoInteractions(service);
    }

    @Test void explicitAmountDelegatesToPaymentService() {
        PaymentService service = mock(PaymentService.class);
        UUID orderId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        MoneyAmount amount = new MoneyAmount(new BigDecimal("1.00"));
        when(service.confirm(orderId, amount, "valid-payment-key")).thenReturn(
                new CommandResult(200, paymentId, "/api/v1/orders/" + orderId,
                        "{\"id\":\"" + paymentId + "\"}"));

        var response = new PaymentController(service).confirm(
                orderId, "valid-payment-key", new PaymentController.PaymentRequest(amount));
        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verify(service).confirm(orderId, amount, "valid-payment-key");
    }
}
