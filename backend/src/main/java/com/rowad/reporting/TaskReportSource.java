package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import com.rowad.reporting.ReportPeriodResolver.Period;
import java.sql.Timestamp;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** One row per saved task; option names remain saved snapshots. */
@Component
final class TaskReportSource {
    record Option(String code, String label) {}
    record Task(UUID id, String number, String status, UUID creatorId, String creator,
            UUID technicianId, String technician, List<Option> options,
            String failureReason, Instant createdAt, Instant startedAt, Instant endedAt) {}

    private final NamedParameterJdbcTemplate jdbc;

    TaskReportSource(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    List<Task> load(Period period, ReportFilter filter, boolean overview) {
        String dateColumn = switch (period.basis()) {
            case CREATION -> "t.created_at";
            case TASK_START -> "t.started_at";
            case TASK_END -> "t.ended_at";
            default -> throw new IllegalArgumentException("Task date basis required");
        };
        MapSqlParameterSource parameters = new MapSqlParameterSource();
        StringBuilder where = new StringBuilder(" WHERE TRUE ");
        // An unbounded start/finish basis still excludes tasks lacking that event.
        if (period.basis() != DateBasis.CREATION)
            where.append("AND ").append(dateColumn).append(" IS NOT NULL ");
        if (period.startInclusive() != null) {
            where.append("AND ").append(dateColumn).append(" >= :first ");
            parameters.addValue("first", Timestamp.from(period.startInclusive()));
        }
        if (period.endExclusive() != null) {
            where.append("AND ").append(dateColumn).append(" < :end ");
            parameters.addValue("end", Timestamp.from(period.endExclusive()));
        }
        addUuid(where, parameters, filter, "creatorId", "t.created_by");
        addUuid(where, parameters, filter, "technicianId", "t.assigned_technician_id");
        String state = filter.values().get(overview ? "status" : "outcome");
        if (state != null) {
            where.append("AND t.status=:state ");
            parameters.addValue("state", state);
        }
        String option = filter.values().get("option");
        if (option != null) {
            where.append("AND EXISTS (SELECT 1 FROM task_application_option selected "
                    + "WHERE selected.task_id=t.id AND selected.option_code=:option) ");
            parameters.addValue("option", option);
        }
        return jdbc.query("SELECT t.id,t.display_number,t.status,t.created_by,"
                + "creator.display_name AS creator,t.assigned_technician_id,"
                + "technician.display_name AS technician,t.failure_reason,t.created_at,"
                + "t.started_at,t.ended_at,options.labels,options.codes "
                + "FROM production_task t JOIN app_user creator ON creator.id=t.created_by "
                + "LEFT JOIN app_user technician ON technician.id=t.assigned_technician_id "
                + "LEFT JOIN LATERAL (SELECT string_agg(encode(convert_to(a.label_snapshot,'UTF8'),'base64'),',' ORDER BY a.option_code) "
                + "AS labels,string_agg(a.option_code,',' ORDER BY a.option_code) AS codes "
                + "FROM task_application_option a WHERE a.task_id=t.id) options ON TRUE "
                + where + "ORDER BY " + dateColumn + " DESC,t.id DESC", parameters,
                (rs, index) -> new Task(rs.getObject("id", UUID.class),
                        rs.getString("display_number"), rs.getString("status"),
                        rs.getObject("created_by", UUID.class), rs.getString("creator"),
                        rs.getObject("assigned_technician_id", UUID.class),
                        rs.getString("technician"), options(rs.getString("codes"),
                                rs.getString("labels")), rs.getString("failure_reason"),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("started_at")),
                        instant(rs.getTimestamp("ended_at"))));
    }

    private static void addUuid(StringBuilder where, MapSqlParameterSource parameters,
            ReportFilter filter, String key, String column) {
        String raw = filter.values().get(key);
        if (raw != null) {
            where.append("AND ").append(column).append("=:").append(key).append(' ');
            parameters.addValue(key, UUID.fromString(raw));
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static List<Option> options(String codes, String labels) {
        if (codes == null) return List.of();
        String[] keys = codes.split(",");
        String[] encoded = labels.split(",");
        if (keys.length != encoded.length) throw new IllegalStateException("Option labels differ");
        List<Option> result = new ArrayList<>();
        for (int i = 0; i < keys.length; i++) result.add(new Option(keys[i],
                new String(Base64.getMimeDecoder().decode(encoded[i]), StandardCharsets.UTF_8)));
        return List.copyOf(result);
    }
}
