package com.rowad.identity;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class TrustedProxyHeadersFilterTests {
    @Test void untrustedSocketCannotForgeAnyForwardingMetadata() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/auth/csrf");
        request.setRemoteAddr("192.0.2.44"); request.setServerName("local.test");
        request.addHeader("Forwarded", "for=127.0.0.1;host=evil.test;proto=https");
        request.addHeader("X-Real-IP", "127.0.0.1");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        request.addHeader("X-Forwarded-Host", "evil.test");
        request.addHeader("X-Forwarded-Proto", "https");
        new TrustedProxyHeadersFilter("192.0.2.10").doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            var actual = (jakarta.servlet.http.HttpServletRequest) req;
            assertEquals("192.0.2.44", actual.getRemoteAddr());
            assertEquals("192.0.2.44", actual.getAttribute(TrustedProxyHeadersFilter.CLIENT_ADDRESS));
            assertEquals("local.test", actual.getServerName()); assertFalse(actual.isSecure());
            assertNull(actual.getHeader("Forwarded")); assertNull(actual.getHeader("X-Real-IP"));
        });
    }

    @Test void trustedProxyUsesOverwrittenXHeadersAndIgnoresStandardForwardedAndPrefix() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/auth/csrf");
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("Forwarded", "for=198.51.100.77;host=evil.test;proto=http");
        request.addHeader("X-Real-IP", "203.0.113.42"); request.addHeader("X-Forwarded-For", "203.0.113.42");
        request.addHeader("X-Forwarded-Host", "accounting.test"); request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Port", "443"); request.addHeader("X-Forwarded-Prefix", "/evil");
        new TrustedProxyHeadersFilter("192.0.2.10").doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            var actual = (jakarta.servlet.http.HttpServletRequest) req;
            assertEquals("203.0.113.42", actual.getRemoteAddr());
            assertEquals("192.0.2.10", actual.getAttribute(TrustedProxyHeadersFilter.SOCKET_ADDRESS));
            assertEquals("203.0.113.42", actual.getAttribute(TrustedProxyHeadersFilter.CLIENT_ADDRESS));
            assertEquals("accounting.test", actual.getServerName()); assertTrue(actual.isSecure());
            assertEquals("/api/v1/auth/csrf", actual.getRequestURI());
        });
    }
}
