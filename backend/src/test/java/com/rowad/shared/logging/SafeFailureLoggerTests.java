package com.rowad.shared.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.rowad.shared.api.RequestIdFilter;
import com.rowad.shared.api.RequestIds;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeFailureLoggerTests {
    @Test
    void serverIssuedIdIsOpaqueAndMdcIsClearedAfterRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/orders/private");
        request.addHeader(RequestIds.HEADER, "attacker-chosen-id");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> inside = new AtomicReference<>();
        new RequestIdFilter().doFilter(request, response,
                (incoming, outgoing) -> inside.set(MDC.get("requestId")));
        String id = response.getHeader(RequestIds.HEADER);
        assertEquals(id, inside.get());
        assertEquals(id, UUID.fromString(id).toString());
        assertFalse("attacker-chosen-id".equals(id));
        assertNull(MDC.get("requestId"));
    }

    @Test
    void failureLogUsesTemplateAndClassWithoutExceptionOrRequestText() {
        Logger logger = (Logger) LoggerFactory.getLogger(SafeFailureLogger.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("POST",
                    "/api/v1/orders/customer-secret");
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                    "/api/v1/orders/{id}");
            String id = RequestIds.current(request);
            new SafeFailureLogger().record(request, "INTERNAL_ERROR", 500,
                    new IllegalStateException("password=secret-token customer-private-text"));
            String line = captured.list.getLast().getFormattedMessage();
            assertTrue(line.contains("requestId=" + id));
            assertTrue(line.contains("route=/api/v1/orders/{id}"));
            assertTrue(line.contains("exception=IllegalStateException"));
            assertTrue(line.contains("rootException=IllegalStateException"));
            assertTrue(line.contains("appFrame="));
            assertFalse(line.contains("secret-token"));
            assertFalse(line.contains("customer-private-text"));
            assertFalse(line.contains("customer-secret"));
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }
}
