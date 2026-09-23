package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Database-backed independent username and client-IP login limits. */
@Service
public final class LoginThrottle {
    static final int USERNAME_LIMIT = 5;
    static final int IP_LIMIT = 30;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Set<String> trustedProxies;

    public LoginThrottle(JdbcTemplate jdbc, PlatformTransactionManager manager,
            @Value("${rowad.security.trusted-proxy-addresses:}") String trustedProxyAddresses) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.trustedProxies = trustedProxyAddresses.isBlank() ? Set.of()
                : Arrays.stream(trustedProxyAddresses.split(","))
                        .map(String::strip).filter(value -> !value.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
    }

    public void check(String username, HttpServletRequest request) {
        if (blocked("USERNAME", hash(normalizeSubmitted(username)))
                || blocked("IP", hash(clientIp(request)))) {
            throw limited();
        }
    }

    public void failure(String username, HttpServletRequest request) {
        String userHash = hash(normalizeSubmitted(username));
        String ipHash = hash(clientIp(request));
        transactions.executeWithoutResult(status -> {
            record("USERNAME", userHash, USERNAME_LIMIT);
            record("IP", ipHash, IP_LIMIT);
        });
    }

    public void success(String username) {
        String userHash = hash(normalizeSubmitted(username));
        transactions.executeWithoutResult(status -> jdbc.update(
                "DELETE FROM login_throttle WHERE scope = 'USERNAME' AND subject_hash = ?", userHash));
    }

    private boolean blocked(String scope, String subjectHash) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM login_throttle WHERE scope = ? AND subject_hash = ? "
                        + "AND blocked_until > clock_timestamp())", Boolean.class, scope, subjectHash));
    }

    private void record(String scope, String subjectHash, int limit) {
        jdbc.queryForObject("INSERT INTO login_throttle(scope,subject_hash,window_started_at,"
                + "failure_count,blocked_until,updated_at) "
                + "VALUES (?,?,clock_timestamp(),1,NULL,clock_timestamp()) "
                + "ON CONFLICT (scope,subject_hash) DO UPDATE SET "
                + "failure_count = CASE WHEN login_throttle.window_started_at <= "
                + "clock_timestamp() - INTERVAL '15 minutes' THEN 1 "
                + "ELSE login_throttle.failure_count + 1 END, "
                + "window_started_at = CASE WHEN login_throttle.window_started_at <= "
                + "clock_timestamp() - INTERVAL '15 minutes' THEN clock_timestamp() "
                + "ELSE login_throttle.window_started_at END, "
                + "blocked_until = CASE WHEN login_throttle.blocked_until > clock_timestamp() "
                + "THEN login_throttle.blocked_until WHEN login_throttle.window_started_at <= "
                + "clock_timestamp() - INTERVAL '15 minutes' THEN NULL "
                + "WHEN login_throttle.failure_count + 1 >= ? THEN "
                + "clock_timestamp() + INTERVAL '15 minutes' ELSE NULL END, "
                + "updated_at = clock_timestamp() RETURNING failure_count",
                Integer.class, scope, subjectHash, limit);
    }

    private String clientIp(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        String forwarded = request.getHeader("X-Real-IP");
        if (trustedProxies.contains(peer) && forwarded != null
                && forwarded.length() <= 45 && forwarded.matches("[0-9a-fA-F:.]+")) {
            return forwarded.toLowerCase(Locale.ROOT);
        }
        return peer == null ? "unknown" : peer.toLowerCase(Locale.ROOT);
    }

    private static String normalizeSubmitted(String username) {
        try { return UsernameNormalizer.normalize(username); }
        catch (IllegalArgumentException invalid) {
            return username == null ? "<missing>" : username.strip().toLowerCase(Locale.ROOT);
        }
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static BusinessRuleException limited() {
        return BusinessRuleException.throttled("LOGIN_THROTTLED",
                "محاولات دخول كثيرة. حاول مرة أخرى لاحقاً.");
    }
}
