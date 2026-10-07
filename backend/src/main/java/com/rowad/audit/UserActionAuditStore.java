package com.rowad.audit;

import java.util.UUID;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Autocommitted writes outside the business transaction preserve rejected attempts. */
@Component
public final class UserActionAuditStore {
    private final JdbcTemplate jdbc;

    public UserActionAuditStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void begin(UUID id, UUID requestId, UUID actorId, String method, String path,
            String sourceIp, String userAgent, String activity) {
        jdbc.update("INSERT INTO user_action_audit(id,request_id,actor_user_id,actor_username,method,"
                + "request_path,source_ip,user_agent,activity) VALUES (?,?,?,?,?,?,?,?,?)",
                id, requestId, actorId, username(actorId), method, path, sourceIp, userAgent, activity);
    }

    public void finish(UUID id, UUID actorId, String attemptedUsername, String routePattern,
            int status, long durationMs) {
        String outcome = status < 400 ? "SUCCESS" : status == 401 || status == 403
                ? "DENIED" : "FAILED";
        jdbc.update("INSERT INTO user_action_audit_result(audit_id,actor_user_id,actor_username,"
                + "attempted_username,route_pattern,http_status,duration_ms,outcome) "
                + "VALUES (?,?,?,?,?,?,?,?)", id, actorId, username(actorId), attemptedUsername, routePattern,
                status, durationMs, outcome);
    }

    private String username(UUID actorId) {
        if (actorId == null) return null;
        List<String> names = jdbc.query("SELECT username FROM app_user WHERE id = ?",
                (row, index) -> row.getString(1), actorId);
        return names.isEmpty() ? null : names.getFirst();
    }
}
