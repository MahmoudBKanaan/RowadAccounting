package com.rowad.identity;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.MapSession;
import static org.junit.jupiter.api.Assertions.*;

class EventSessionLifetimeTests {
    private static final Instant NOW = Instant.parse("2026-10-07T07:00:00Z");
    private final SessionPolicy policy = new SessionPolicy(Clock.fixed(NOW, ZoneOffset.UTC));
    private MapSession live() {
        MapSession s = new MapSession();
        s.setMaxInactiveInterval(Duration.ofHours(1));
        s.setLastAccessedTime(Instant.now());
        s.setAttribute(SessionPolicy.LOGIN_AT, NOW.minusSeconds(120).toEpochMilli());
        s.setAttribute(SessionPolicy.HUMAN_AT, NOW.minusSeconds(60).toEpochMilli());
        return s;
    }
    @Test void repeatedStreamLivenessReadsNeverRenewHumanOrAbsoluteDeadline() {
        MapSession s = live();
        long login = s.getAttribute(SessionPolicy.LOGIN_AT), human = s.getAttribute(SessionPolicy.HUMAN_AT);
        for (int n=0;n<1000;n++) assertTrue(policy.isLive(s));
        assertEquals(login, (Long)s.getAttribute(SessionPolicy.LOGIN_AT));
        assertEquals(human, (Long)s.getAttribute(SessionPolicy.HUMAN_AT));
        s.setAttribute(SessionPolicy.HUMAN_AT, NOW.minusSeconds(3600).toEpochMilli());
        assertFalse(policy.isLive(s));
        s.setAttribute(SessionPolicy.HUMAN_AT, NOW.toEpochMilli());
        s.setAttribute(SessionPolicy.LOGIN_AT, NOW.minusSeconds(12*3600).toEpochMilli());
        assertFalse(policy.isLive(s));
    }
    @Test void repositoryExpiryAndInvalidHumanStateFailClosed() {
        assertFalse(policy.isLive(null));
        MapSession s=live();s.setLastAccessedTime(Instant.now().minusSeconds(3601));assertFalse(policy.isLive(s));
        s=live();s.removeAttribute(SessionPolicy.HUMAN_AT);assertFalse(policy.isLive(s));
        s=live();s.setAttribute(SessionPolicy.HUMAN_AT,NOW.plusSeconds(1).toEpochMilli());assertFalse(policy.isLive(s));
        s=live();s.setAttribute(SessionPolicy.LOGIN_AT,NOW.plusSeconds(1).toEpochMilli());assertFalse(policy.isLive(s));
    }
    @Test void identityCsrfEventsAndExplicitBackgroundCannotRenewIdleEvenWithHumanHeader() {
        for(String path: new String[]{"/api/v1/events","/api/v1/auth/me","/api/v1/auth/csrf","/api/v1/notifications/status"}) {
            MockHttpSession s=new MockHttpSession();policy.begin(s);
            long old=NOW.minusSeconds(3599).toEpochMilli();s.setAttribute(SessionPolicy.HUMAN_AT,old);
            MockHttpServletRequest r=new MockHttpServletRequest("GET",path);r.setSession(s);r.addHeader("X-Rowad-Activity","human");
            assertTrue(policy.enforce(r));assertEquals(old,(Long)s.getAttribute(SessionPolicy.HUMAN_AT));
        }
        MockHttpSession s=new MockHttpSession();policy.begin(s);long old=NOW.minusSeconds(3599).toEpochMilli();s.setAttribute(SessionPolicy.HUMAN_AT,old);
        MockHttpServletRequest r=new MockHttpServletRequest("GET","/api/v1/orders");r.setSession(s);r.addHeader("X-Rowad-Activity","background");
        assertTrue(policy.enforce(r));assertEquals(old,(Long)s.getAttribute(SessionPolicy.HUMAN_AT));
    }
    @Test void realActivityMayRenewIdleButCannotCrossAbsoluteBoundary() {
        MockHttpSession s=new MockHttpSession();policy.begin(s);long login=NOW.minusSeconds(12*3600).toEpochMilli();s.setAttribute(SessionPolicy.LOGIN_AT,login);
        MockHttpServletRequest r=new MockHttpServletRequest("GET","/api/v1/orders");r.setSession(s);r.addHeader("X-Rowad-Activity","human");
        assertFalse(policy.enforce(r));assertTrue(s.isInvalid());
    }
}
