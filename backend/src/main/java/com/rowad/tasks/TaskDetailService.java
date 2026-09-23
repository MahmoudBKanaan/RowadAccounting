package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyDecision;
import com.rowad.identity.ScopedReadService;
import com.rowad.operations.BusinessRuleException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

/** Read-only detail projection; no storage key or filesystem path leaves the server. */
@Service
public class TaskDetailService {
    public record Attachment(UUID id, String kind, int position, String originalName,
            long byteSize, String mimeClassification) {}
    public record Option(String code, String label) {}
    public record ActionHint(String name, boolean permitted, String reason) {
        static ActionHint from(PolicyDecision decision) {
            return new ActionHint(decision.name(), decision.permitted(), decision.reason());
        }
    }
    public record Detail(UUID id, String displayNumber, UUID createdBy, String title,
            String creatorName, String description, String conditions, String status,
            UUID assignedTechnicianId, String technicianName,
            Instant startedAt, Instant endedAt, String failureReason, Instant createdAt,
            Instant updatedAt, long version, List<Option> applicationOptions,
            List<Attachment> attachments, List<ActionHint> availableActions) {
        public Detail {
            applicationOptions = List.copyOf(applicationOptions);
            attachments = List.copyOf(attachments);
            availableActions = List.copyOf(availableActions);
        }
    }

    private final ScopedReadService reads;
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;
    private final TaskPolicy policy;

    public TaskDetailService(ScopedReadService reads, JdbcTemplate jdbc,
            AuthorizationPolicy authorization, TaskPolicy policy) {
        this.reads = reads;
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.policy = policy;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail get(UUID id) {
        TaskPolicy.Facts facts = reads.task(id); // Scope first; inaccessible IDs look absent.
        List<Attachment> files = jdbc.query("SELECT f.id,a.kind,a.position,f.original_name,"
                + "f.byte_size,f.mime_classification FROM task_attachment a "
                + "JOIN file_object f ON f.id=a.file_id WHERE a.task_id=? "
                + "ORDER BY a.position", (row, index) -> new Attachment(
                        row.getObject(1, UUID.class), row.getString(2), row.getInt(3),
                        row.getString(4), row.getLong(5), row.getString(6)), id);
        List<Option> options = jdbc.query("SELECT option_code,label_snapshot "
                + "FROM task_application_option WHERE task_id=? ORDER BY option_code",
                (row, index) -> new Option(row.getString(1), row.getString(2)), id);
        var actor = authorization.currentActor();
        // Advertise only released actions; all remain independently guarded at command time.
        List<ActionHint> actions = List.of(TaskPolicy.Action.UPDATE, TaskPolicy.Action.DELETE,
                TaskPolicy.Action.START, TaskPolicy.Action.COMPLETE, TaskPolicy.Action.FAIL)
                .stream().map(action -> ActionHint.from(
                        policy.decide(actor, facts, action, facts.version()))).toList();
        List<Detail> found = jdbc.query("SELECT t.id,t.display_number,t.created_by,t.title,"
                + "creator.display_name AS creator_name,t.description,t.conditions,t.status,"
                + "t.assigned_technician_id,technician.display_name AS technician_name,"
                + "t.started_at,t.ended_at,t.failure_reason,t.created_at,t.updated_at,t.version "
                + "FROM production_task t JOIN app_user creator ON creator.id=t.created_by "
                + "LEFT JOIN app_user technician ON technician.id=t.assigned_technician_id "
                + "WHERE t.id=?",
                (row, index) -> new Detail(row.getObject(1, UUID.class), row.getString(2),
                        row.getObject(3, UUID.class), row.getString(4), row.getString(5),
                        row.getString(6), row.getString(7), row.getString(8),
                        row.getObject(9, UUID.class), row.getString(10),
                        row.getTimestamp(11) == null ? null : row.getTimestamp(11).toInstant(),
                        row.getTimestamp(12) == null ? null : row.getTimestamp(12).toInstant(),
                        row.getString(13), row.getTimestamp(14).toInstant(),
                        row.getTimestamp(15).toInstant(), row.getLong(16), options, files,
                        actions), id);
        if (found.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                "لم يتم العثور على المورد المطلوب.");
        return found.getFirst();
    }
}
