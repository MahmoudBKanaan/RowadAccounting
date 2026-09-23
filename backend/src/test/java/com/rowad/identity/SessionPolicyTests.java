package com.rowad.identity;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import static org.junit.jupiter.api.Assertions.*;

class SessionPolicyTests {
    private static final class MovingClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-09-22T00:00:00Z"));
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
        void advanceSeconds(long seconds) { now.updateAndGet(value -> value.plusSeconds(seconds)); }
    }

    private MockHttpServletRequest request(MockHttpSession session, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setSession(session);
        return request;
    }

    @Test
    void notificationTrafficNeverRenewsHumanIdleDeadline() {
        MovingClock clock = new MovingClock();
        SessionPolicy policy = new SessionPolicy(clock);
        MockHttpSession session = new MockHttpSession();
        policy.begin(session);
        long initialHuman = (Long) session.getAttribute(SessionPolicy.HUMAN_AT);
        clock.advanceSeconds(59 * 60);
        assertTrue(policy.enforce(request(session, "/api/v1/events")));
        MockHttpServletRequest fallback = request(session, "/api/v1/orders");
        fallback.addHeader("X-Rowad-Activity", "background");
        assertTrue(policy.enforce(fallback));
        assertEquals(initialHuman, session.getAttribute(SessionPolicy.HUMAN_AT));
        clock.advanceSeconds(60);
        assertFalse(policy.enforce(request(session, "/api/v1/events")));
        assertTrue(session.isInvalid());
    }

    @Test
    void humanUseRenewsIdleButNeverAbsoluteLifetime() {
        MovingClock clock = new MovingClock();
        SessionPolicy policy = new SessionPolicy(clock);
        MockHttpSession session = new MockHttpSession();
        policy.begin(session);
        for (int hour = 1; hour <= 12; hour++) {
            clock.advanceSeconds(59 * 60);
            assertTrue(policy.enforce(request(session, "/api/v1/catalog/items")));
        }
        clock.advanceSeconds(12 * 60);
        assertFalse(policy.enforce(request(session, "/api/v1/catalog/items")));
    }
}
