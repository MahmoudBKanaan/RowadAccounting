package com.rowad.shared.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Opaque server-issued correlation ID; inbound IDs are deliberately ignored. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class RequestIdFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String prior = MDC.get("requestId");
        String generated = RequestIds.current(request);
        response.setHeader(RequestIds.HEADER, generated);
        MDC.put("requestId", generated);
        try {
            chain.doFilter(request, response);
        } finally {
            if (prior == null) MDC.remove("requestId");
            else MDC.put("requestId", prior);
        }
    }
}
