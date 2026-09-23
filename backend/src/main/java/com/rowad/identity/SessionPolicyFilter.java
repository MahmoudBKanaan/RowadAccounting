package com.rowad.identity;

import com.rowad.shared.api.ApiSecurityErrors;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/** Runs inside the security chain before CSRF and endpoint authorization. */
final class SessionPolicyFilter extends OncePerRequestFilter {
    private final SessionPolicy policy;
    private final SessionRevocationService revocations;
    private final ObjectMapper mapper;

    SessionPolicyFilter(SessionPolicy policy, SessionRevocationService revocations,
            ObjectMapper mapper) {
        this.policy = policy;
        this.revocations = revocations;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        if (!policy.enforce(request)) {
            ApiSecurityErrors.write(request, response, mapper, 401, "SESSION_EXPIRED",
                    "انتهت الجلسة. يرجى تسجيل الدخول مجدداً.");
            return;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof SessionActor actor
                && !revocations.isCurrent(actor)) {
            var session = request.getSession(false);
            if (session != null) session.invalidate();
            SecurityContextHolder.clearContext();
            ApiSecurityErrors.write(request, response, mapper, 401, "SESSION_REVOKED",
                    "أُلغيت الجلسة. يرجى تسجيل الدخول مجدداً.");
            return;
        }
        chain.doFilter(request, response);
    }
}
