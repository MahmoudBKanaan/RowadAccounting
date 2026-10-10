package com.rowad.identity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/** Establish proxy trust from the socket peer before any forwarded processing. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public final class TrustedProxyHeadersFilter extends OncePerRequestFilter {
    static final String CLIENT_ADDRESS = TrustedProxyHeadersFilter.class.getName() + ".client";
    public static final String SOCKET_ADDRESS = TrustedProxyHeadersFilter.class.getName() + ".socket";
    private static final Set<String> ALLOWED = Set.of("x-forwarded-for", "x-forwarded-host",
            "x-forwarded-proto", "x-forwarded-port", "x-real-ip");
    private final List<String> proxies;
    private final ForwardedHeaderFilter forwarding = new ForwardedHeaderFilter();

    public TrustedProxyHeadersFilter(@Value("${rowad.security.trusted-proxy-addresses:}") String addresses) {
        proxies = Arrays.stream(addresses.split(",")).map(String::strip)
                .filter(s -> !s.isEmpty()).toList();
    }

    @Override protected void doFilterInternal(HttpServletRequest request,
            HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
        String peer = request.getRemoteAddr();
        boolean trusted = isTrusted(peer);
        request.setAttribute(SOCKET_ADDRESS, peer);
        String real = request.getHeader("X-Real-IP");
        request.setAttribute(CLIENT_ADDRESS, trusted && isLiteralAddress(real) ? real.toLowerCase(Locale.ROOT) : peer);
        var sanitized = new HttpServletRequestWrapper(request) {
            private boolean allowed(String name) {
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.equals("forwarded")) return false;
                if (lower.startsWith("x-forwarded-") || lower.equals("x-real-ip"))
                    return trusted && ALLOWED.contains(lower);
                return true;
            }
            @Override public String getHeader(String name) { return allowed(name) ? super.getHeader(name) : null; }
            @Override public Enumeration<String> getHeaders(String name) {
                return allowed(name) ? super.getHeaders(name) : Collections.emptyEnumeration();
            }
            @Override public Enumeration<String> getHeaderNames() {
                return Collections.enumeration(Collections.list(super.getHeaderNames()).stream().filter(this::allowed).toList());
            }
        };
        forwarding.doFilter(sanitized, response, chain);
    }

    private boolean isTrusted(String peer) {
        if (peer == null) return false;
        for (String proxy : proxies) {
            if (proxy.equalsIgnoreCase(peer)) return true;
            // Compose's web service has a private, dynamically assigned address.
            // Only explicitly configured names are resolved; header values never are.
            try {
                for (InetAddress address : InetAddress.getAllByName(proxy))
                    if (address.getHostAddress().equalsIgnoreCase(peer)) return true;
            } catch (UnknownHostException unavailable) { /* fail closed to the socket peer */ }
        }
        return false;
    }

    private static boolean isLiteralAddress(String value) {
        if (value == null || value.length() > 45 || !value.matches("[0-9a-fA-F:.]+")) return false;
        if (value.contains(":")) {
            try { InetAddress.getByName(value); return true; }
            catch (UnknownHostException invalid) { return false; }
        }
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (!part.matches("[0-9]{1,3}") || Integer.parseInt(part) > 255) return false;
        }
        return true;
    }
}
