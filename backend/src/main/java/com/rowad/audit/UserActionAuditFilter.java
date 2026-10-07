package com.rowad.audit;

import com.rowad.identity.SessionActor;
import com.rowad.shared.api.ApiSecurityErrors;
import com.rowad.shared.api.RequestIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.Set;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.ObjectMapper;

/** Records every server-observable browser API request, including failures. */
public final class UserActionAuditFilter extends OncePerRequestFilter {
    public static final String LOGIN_NAME_ATTRIBUTE = UserActionAuditFilter.class.getName() + ".loginName";
    private static final Logger LOG = LoggerFactory.getLogger(UserActionAuditFilter.class);
    private final UserActionAuditStore store;
    private final ObjectMapper mapper;
    private final Set<String> trustedProxies;

    public UserActionAuditFilter(UserActionAuditStore store, ObjectMapper mapper,
            String trustedProxyAddresses) {
        this.store = store;
        this.mapper = mapper;
        this.trustedProxies = trustedProxyAddresses == null || trustedProxyAddresses.isBlank()
                ? Set.of() : Arrays.stream(trustedProxyAddresses.split(","))
                        .map(String::strip).filter(value -> !value.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        UUID id = UUID.randomUUID();
        UUID requestId = UUID.fromString(RequestIds.current(request));
        UUID before = actorId();
        try {
            store.begin(id, requestId, before, method(request.getMethod()),
                    path(request.getRequestURI()), clientIp(request),
                    clean(request.getHeader("User-Agent"), 256), activity(request.getHeader("X-Rowad-Activity")));
        } catch (RuntimeException unavailable) {
            LOG.error("event=audit_unavailable requestId={}", requestId);
            ApiSecurityErrors.write(request, response, mapper, 503, "AUDIT_UNAVAILABLE",
                    "سجل الإجراءات غير متاح. لم تُنفذ العملية.");
            return;
        }
        long start = System.nanoTime();
        boolean threw = false;
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException failure) {
            threw = true;
            throw failure;
        } finally {
            int status = response.getStatus();
            if (threw && status < 400) status = 500;
            UUID after = actorId();
            Object attempted = request.getAttribute(LOGIN_NAME_ATTRIBUTE);
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            try {
                store.finish(id, after == null ? before : after,
                        attempted instanceof String s ? clean(s, 256) : null,
                        pattern instanceof String s ? clean(s, 160) : null,
                        status, Math.max(0, (System.nanoTime() - start) / 1_000_000));
            } catch (RuntimeException unavailable) {
                // The immutable attempt survives. Never overwrite a committed
                // business response with a misleading failure after dispatch.
                LOG.error("event=audit_result_unavailable requestId={}", requestId);
            }
        }
    }

    static UUID actorId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof SessionActor actor
                ? actor.userId() : null;
    }

    static String method(String value) {
        return value != null && value.matches("[A-Z]{1,12}") ? value : "UNKNOWN";
    }

    static String path(String value) {
        return value != null && value.matches("/api/v1/[A-Za-z0-9_./%{}:-]{0,504}")
                && value.length() <= 512 ? value : "/api/v1/[invalid-path]";
    }

    static String sourceIp(String value) {
        return value != null && value.matches("[0-9a-fA-F.:]{1,64}") ? value : "unknown";
    }

    private String clientIp(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        String forwarded = request.getHeader("X-Real-IP");
        return sourceIp(trustedProxies.contains(peer) && forwarded != null ? forwarded : peer);
    }

    static String clean(String value, int max) {
        if (value == null) return null;
        String sanitized = value.replaceAll("[\\p{Cntrl}]+", " ").strip();
        return sanitized.length() <= max ? sanitized : sanitized.substring(0, max);
    }

    static String activity(String value) {
        return "human".equals(value) ? "HUMAN" : "background".equals(value)
                ? "BACKGROUND" : "UNSPECIFIED";
    }
}
