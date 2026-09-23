package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Current selectable labels; saved tasks keep their own label snapshots. */
@Service
public class TaskOptionService {
    public record Option(String code, String label) {}

    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;

    public TaskOptionService(JdbcTemplate jdbc, AuthorizationPolicy authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    @Transactional(readOnly = true)
    public List<Option> listActive() {
        var actor = authorization.currentActor();
        if (!actor.has("tasks.create") && !actor.has("tasks.update.own")) {
            throw new AccessDeniedException("ليست لديك صلاحية لهذه العملية.");
        }
        return jdbc.query("SELECT code,name_ar FROM application_option "
                + "WHERE active=true ORDER BY CASE code "
                + "WHEN 'CLEAR_ACRYLIC' THEN 1 WHEN 'METAL_BOARD' THEN 2 "
                + "WHEN 'CUSTOMER_WALL' THEN 3 WHEN 'VINYL_BOARD' THEN 4 "
                + "WHEN 'FOREX' THEN 5 WHEN 'WHITE_ACRYLIC' THEN 6 "
                + "WHEN 'BLACK_ACRYLIC' THEN 7 ELSE 8 END,code",
                (row, index) -> new Option(row.getString(1), row.getString(2)));
    }
}
