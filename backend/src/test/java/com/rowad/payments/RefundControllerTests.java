package com.rowad.payments;

import com.rowad.shared.commands.CommandResult;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RefundControllerTests {
    @Test void missingBodyDelegatesAsNoNote() {
        RefundService service = mock(RefundService.class);
        UUID orderId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        when(service.confirm(orderId, null, "refund-key")).thenReturn(new CommandResult(
                200, refundId, "/api/v1/orders/" + orderId,
                "{\"id\":\"" + refundId + "\"}"));

        var response = new RefundController(service).confirm(orderId, "refund-key", null);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verify(service).confirm(orderId, null, "refund-key");
    }

    @Test void optionalNoteIsTheOnlyValueDelegated() {
        RefundService service = mock(RefundService.class);
        UUID orderId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        when(service.confirm(orderId, "سبب اختباري", "refund-key")).thenReturn(
                new CommandResult(200, refundId, "/api/v1/orders/" + orderId,
                        "{\"id\":\"" + refundId + "\"}"));

        new RefundController(service).confirm(orderId, "refund-key",
                new RefundRequest("سبب اختباري"));

        verify(service).confirm(orderId, "سبب اختباري", "refund-key");
    }
}
