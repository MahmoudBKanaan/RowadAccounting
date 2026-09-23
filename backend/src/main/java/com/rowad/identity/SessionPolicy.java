package com.rowad.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

/** Absolute and human-idle deadlines are independent of JDBC last-access time. */
@Component
public final class SessionPolicy {
    static final String LOGIN_AT = SessionPolicy.class.getName() + ".loginAt";
    static final String HUMAN_AT = SessionPolicy.class.getName() + ".humanAt";
    public static final Duration HUMAN_IDLE = Duration.ofMinutes(60);
    public static final Duration ABSOLUTE = Duration.ofHours(12);
    private final Clock clock;

    public SessionPolicy(Clock clock) { this.clock = clock; }

    public void begin(HttpSession session) {
        long now = clock.millis();
        session.setAttribute(LOGIN_AT, now);
        session.setAttribute(HUMAN_AT, now);
        session.setMaxInactiveInterval((int) HUMAN_IDLE.toSeconds());
    }

    public boolean enforce(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) return true;
        Object loginValue = session.getAttribute(LOGIN_AT);
        if (!(loginValue instanceof Long loginAt)) return true; // anonymous CSRF session
        Object humanValue = session.getAttribute(HUMAN_AT);
        if (!(humanValue instanceof Long humanAt)) {
            session.invalidate();
            return false;
        }
        long now = clock.millis();
        if (now < loginAt || now < humanAt
                || now - loginAt >= ABSOLUTE.toMillis()
                || now - humanAt >= HUMAN_IDLE.toMillis()) {
            session.invalidate();
            return false;
        }
        if (isHumanActivity(request)) session.setAttribute(HUMAN_AT, now);
        return true;
    }

    public Instant absoluteExpiry(HttpSession session) {
        return Instant.ofEpochMilli((Long) session.getAttribute(LOGIN_AT)).plus(ABSOLUTE);
    }

    public Instant humanIdleExpiry(HttpSession session) {
        return Instant.ofEpochMilli((Long) session.getAttribute(HUMAN_AT)).plus(HUMAN_IDLE);
    }

    /** Fresh repository state for background responses; never updates human activity. */
    public boolean isLive(Session session) {
        if (session == null || session.isExpired()) return false;
        Object login = session.getAttribute(LOGIN_AT);
        Object human = session.getAttribute(HUMAN_AT);
        if (!(login instanceof Long loginAt) || !(human instanceof Long humanAt)) return false;
        long now = clock.millis();
        return now >= loginAt && now >= humanAt
                && now - loginAt < ABSOLUTE.toMillis()
                && now - humanAt < HUMAN_IDLE.toMillis();
    }

    static boolean isHumanActivity(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.equals("/api/v1/events") || path.startsWith("/api/v1/notifications/")
                || path.equals("/api/v1/auth/csrf") || path.equals("/api/v1/auth/me")) return false;
        return !"background".equalsIgnoreCase(request.getHeader("X-Rowad-Activity"));
    }
}
