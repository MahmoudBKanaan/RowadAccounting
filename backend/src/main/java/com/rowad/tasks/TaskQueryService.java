package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.AuthorizationPolicy.ReadScope;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.validation.TaskListQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** SQL-scoped task list; option matching uses EXISTS so each task counts once. */
@Service
public class TaskQueryService {
    public record Summary(UUID id, String displayNumber, UUID createdBy,
            String creatorName, String title, String status, UUID assignedTechnicianId,
            String technicianName, Instant createdAt, Instant updatedAt,
            Instant startedAt, Instant endedAt, Integer deliveryHours,
            Instant deliveryDeadlineAt, long version) {}

    private static final String BASE = " FROM production_task t "
            + "JOIN app_user creator ON creator.id=t.created_by "
            + "LEFT JOIN app_user technician ON technician.id=t.assigned_technician_id ";
    private static final String SELECT = "SELECT t.id,t.display_number,t.created_by,"
            + "creator.display_name AS creator_name,t.title,t.status,"
            + "t.assigned_technician_id,technician.display_name AS technician_name,"
            + "t.created_at,t.updated_at,t.started_at,t.ended_at,"
            + "t.delivery_hours,t.delivery_deadline_at,t.version ";

    private final AuthorizationPolicy authorization;
    private final NamedParameterJdbcTemplate sql;
    private final TaskDetailService details;

    public TaskQueryService(AuthorizationPolicy authorization, NamedParameterJdbcTemplate sql,
            TaskDetailService details) {
        this.authorization = authorization;
        this.sql = sql;
        this.details = details;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiPage<Summary> list(TaskListQuery filter) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.taskReadScope(actor);
        MapSqlParameterSource params = filter.bindings(actor.id());
        String where = where(filter, scope);
        Long total = sql.queryForObject("SELECT count(*)" + BASE + where, params, Long.class);
        String direction = filter.page().direction().name();
        String ordering = filter.deadlinePriority()
                ? "t.delivery_deadline_at ASC NULLS LAST,t.created_at ASC,t.id ASC"
                : "t." + filter.page().sortField().sqlColumn() + " " + direction
                        + ",t.id " + direction;
        List<Summary> items = sql.query(SELECT + BASE + where + " ORDER BY " + ordering
                + " LIMIT :limit OFFSET :offset", params, this::summary);
        return new ApiPage<>(items, filter.page().page(), filter.page().size(),
                total == null ? 0 : total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TaskDetailService.Detail detail(UUID id) {
        return details.get(id);
    }

    private static String where(TaskListQuery filter, ReadScope scope) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (scope == ReadScope.OWN) where.append(" AND t.created_by=:actorId");
        if ("NOT_COMPLETED".equals(filter.status())) {
            where.append(" AND t.status<>'COMPLETED'");
        } else if (filter.status() != null) {
            where.append(" AND t.status=:statusFilter");
        }
        if (filter.creatorId() != null) where.append(" AND t.created_by=:creatorFilter");
        if (filter.technicianId() != null) {
            where.append(" AND t.assigned_technician_id=:technicianFilter");
        }
        if (filter.createdFrom() != null) where.append(" AND t.created_at>=:createdFrom");
        if (filter.createdTo() != null) where.append(" AND t.created_at<:createdTo");
        if (!filter.optionCodes().isEmpty()) {
            where.append(" AND EXISTS (SELECT 1 FROM task_application_option opt "
                    + "WHERE opt.task_id=t.id AND opt.option_code IN (:optionCodes))");
        }
        if (filter.myInProgress()) {
            where.append(" AND t.status='IN_PROGRESS' AND t.assigned_technician_id=:actorId");
        }
        if (filter.page().search() != null) {
            where.append(" AND (t.title ILIKE :searchPattern ESCAPE '\\' "
                    + "OR t.display_number ILIKE :searchPattern ESCAPE '\\')");
        }
        return where.toString();
    }

    private Summary summary(ResultSet row, int index) throws SQLException {
        return new Summary(row.getObject("id", UUID.class), row.getString("display_number"),
                row.getObject("created_by", UUID.class), row.getString("creator_name"),
                row.getString("title"), row.getString("status"),
                row.getObject("assigned_technician_id", UUID.class),
                row.getString("technician_name"), row.getTimestamp("created_at").toInstant(),
                row.getTimestamp("updated_at").toInstant(),
                instant(row, "started_at"), instant(row, "ended_at"),
                (Integer) row.getObject("delivery_hours"), instant(row, "delivery_deadline_at"),
                row.getLong("version"));
    }

    private static Instant instant(ResultSet row, String field) throws SQLException {
        var value = row.getTimestamp(field);
        return value == null ? null : value.toInstant();
    }
}
