package com.rowad.audit;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.ApiPage;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Protected, read-only view of the immutable request and result records. */
@Service
public final class UserActionAuditQuery {
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> OUTCOMES = Set.of("SUCCESS", "DENIED", "FAILED", "PENDING");
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;

    public UserActionAuditQuery(JdbcTemplate jdbc, AuthorizationPolicy authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    public record Row(UUID id, UUID requestId, Instant occurredAt, Instant completedAt,
            UUID actorUserId, String actorUsername, String attemptedUsername,
            String method, String requestPath, String routePattern, String sourceIp,
            String userAgent, String activity, Integer httpStatus, Long durationMs,
            String outcome) {}

    public ApiPage<Row> list(int page, int size, UUID actorId, String method,
            String outcome, String search, Instant from, Instant to) {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "audit.read");
        if (page < 0 || page > 1_000_000 || size < 1 || size > 100
                || method != null && !METHODS.contains(method)
                || outcome != null && !OUTCOMES.contains(outcome)
                || search != null && search.codePointCount(0, search.length()) > 100
                || from != null && to != null && !from.isBefore(to)) {
            throw BusinessRuleException.invalidInput("AUDIT_FILTER_INVALID",
                    "مرشحات سجل الإجراءات غير صالحة.");
        }
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (actorId != null) {
            where.append(" AND coalesce(r.actor_user_id,a.actor_user_id)=?"); args.add(actorId);
        }
        if (method != null) { where.append(" AND a.method=?"); args.add(method); }
        if (outcome != null) {
            where.append(" AND coalesce(r.outcome,'PENDING')=?"); args.add(outcome);
        }
        if (search != null && !search.isBlank()) {
            where.append(" AND position(lower(?) in lower(a.request_path || ' ' || "
                    + "coalesce(r.actor_username,a.actor_username,'') || ' ' || "
                    + "coalesce(r.attempted_username,''))) > 0");
            args.add(search.strip());
        }
        if (from != null) { where.append(" AND a.occurred_at>=?"); args.add(Timestamp.from(from)); }
        if (to != null) { where.append(" AND a.occurred_at<?"); args.add(Timestamp.from(to)); }
        String joins = " FROM user_action_audit a LEFT JOIN user_action_audit_result r ON r.audit_id=a.id";
        Long total = jdbc.queryForObject("SELECT count(*)" + joins + where,
                Long.class, args.toArray());
        List<Object> pagedArgs = new ArrayList<>(args);
        pagedArgs.add(size);
        pagedArgs.add((long) page * size);
        List<Row> rows = jdbc.query("SELECT a.id,a.request_id,a.occurred_at,r.completed_at,"
                + "coalesce(r.actor_user_id,a.actor_user_id) AS actor_user_id,"
                + "coalesce(r.actor_username,a.actor_username) AS actor_username,"
                + "r.attempted_username,a.method,a.request_path,r.route_pattern,a.source_ip,"
                + "a.user_agent,a.activity,r.http_status,r.duration_ms,"
                + "coalesce(r.outcome,'PENDING') AS outcome" + joins + where
                + " ORDER BY a.occurred_at DESC,a.id DESC LIMIT ? OFFSET ?",
                (row, index) -> map(row), pagedArgs.toArray());
        return new ApiPage<>(rows, page, size, total == null ? 0 : total);
    }

    private static Row map(ResultSet row) throws SQLException {
        Number statusValue = (Number) row.getObject("http_status");
        Number durationValue = (Number) row.getObject("duration_ms");
        Integer status = statusValue == null ? null : statusValue.intValue();
        Long duration = durationValue == null ? null : durationValue.longValue();
        return new Row(row.getObject("id", UUID.class), row.getObject("request_id", UUID.class),
                row.getTimestamp("occurred_at").toInstant(),
                row.getTimestamp("completed_at") == null ? null
                        : row.getTimestamp("completed_at").toInstant(),
                row.getObject("actor_user_id", UUID.class), row.getString("actor_username"),
                row.getString("attempted_username"), row.getString("method"),
                row.getString("request_path"), row.getString("route_pattern"),
                row.getString("source_ip"), row.getString("user_agent"),
                row.getString("activity"), status, duration, row.getString("outcome"));
    }
}
