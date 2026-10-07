package com.rowad.audit;

import com.rowad.identity.SessionActor;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserActionAuditFilterTests {
    private final UserActionAuditStore store = mock(UserActionAuditStore.class);
    private final UserActionAuditFilter filter = new UserActionAuditFilter(store,
            JsonMapper.builder().build(), "");

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void recordsActorMethodPathAndDeniedOutcomeWithoutRequestBodyOrQuery() throws Exception {
        UUID actor = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(actor, 0), null, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders");
        request.setQueryString("password=never-store-this");
        request.addHeader("X-Rowad-Activity", "human");
        request.setContent("secret-body".getBytes());
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> response.setStatus(403));
        verify(store).begin(any(UUID.class), any(UUID.class), eq(actor), eq("POST"),
                eq("/api/v1/orders"), anyString(), isNull(), eq("HUMAN"));
        verify(store).finish(any(UUID.class), eq(actor), isNull(), isNull(), eq(403), anyLong());
    }

    @Test void capturesSuccessfulLoginIdentityAndOnlyTheSubmittedUsername() throws Exception {
        UUID actor = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            req.setAttribute(UserActionAuditFilter.LOGIN_NAME_ATTRIBUTE, "person@test.com");
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(
                            new SessionActor(actor, 0), null, List.of()));
            response.setStatus(200);
        });
        verify(store).begin(any(UUID.class), any(UUID.class), isNull(), eq("POST"),
                eq("/api/v1/auth/login"), anyString(), isNull(), eq("UNSPECIFIED"));
        verify(store).finish(any(UUID.class), eq(actor), eq("person@test.com"),
                isNull(), eq(200), anyLong());
    }

    @Test void capturesRejectedLoginWithoutAuthenticatedActor() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            req.setAttribute(UserActionAuditFilter.LOGIN_NAME_ATTRIBUTE, "unknown@example.test");
            response.setStatus(401);
        });
        verify(store).finish(any(UUID.class), isNull(), eq("unknown@example.test"),
                isNull(), eq(401), anyLong());
    }

    @Test void refusesActionBeforeDispatchWhenAuditStorageIsUnavailable() throws Exception {
        doThrow(new IllegalStateException("test failure")).when(store).begin(
                any(), any(), any(), any(), any(), any(), any(), any());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> fail("Business route must not run"));
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("AUDIT_UNAVAILABLE"));
        verify(store, never()).finish(any(), any(), any(), any(), anyInt(), anyLong());
    }

    @Test void excludesInternalHealthAndNormalizesUntrustedMetadata() throws Exception {
        MockHttpServletRequest health = new MockHttpServletRequest("GET", "/actuator/health/readiness");
        filter.doFilter(health, new MockHttpServletResponse(), (req, res) -> {});
        verifyNoInteractions(store);
        assertEquals("/api/v1/[invalid-path]", UserActionAuditFilter.path("/api/v1/a?token=x"));
        assertEquals("UNSPECIFIED", UserActionAuditFilter.activity("HUMAN"));
        assertEquals("name value", UserActionAuditFilter.clean("name\r\nvalue", 30));
    }

    @Test void acceptsForwardedAddressOnlyFromConfiguredProxy() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/orders");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", "198.51.100.42");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        verify(store).begin(any(), any(), isNull(), eq("GET"), eq("/api/v1/orders"),
                eq("127.0.0.1"), isNull(), eq("UNSPECIFIED"));

        UserActionAuditStore trustedStore = mock(UserActionAuditStore.class);
        UserActionAuditFilter trusted = new UserActionAuditFilter(trustedStore,
                JsonMapper.builder().build(), "127.0.0.1");
        trusted.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        verify(trustedStore).begin(any(), any(), isNull(), eq("GET"), eq("/api/v1/orders"),
                eq("198.51.100.42"), isNull(), eq("UNSPECIFIED"));
    }

    @Test void keepsCommittedResponseWhenResultStorageFails() throws Exception {
        doThrow(new IllegalStateException("test failure")).when(store).finish(
                any(), any(), any(), any(), anyInt(), anyLong());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> response.setStatus(201));
        assertEquals(201, response.getStatus());
        verify(store).begin(any(), any(), any(), any(), any(), any(), any(), any());
    }
}
