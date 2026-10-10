package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyDecision;
import com.rowad.identity.ScopedReadService;
import com.rowad.operations.BusinessRuleException;
import com.rowad.tasks.files.TaskItemFilename;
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
            String downloadName, long byteSize, String mimeClassification, UUID orderLineId,
            Instant expiresAt, boolean expired) {}
    public record Option(String code, String label) {}
    public record LineOption(UUID orderLineId, String code, String label) {}
    public record ActionHint(String name, boolean permitted, String reason) {
        static ActionHint from(PolicyDecision decision) {
            return new ActionHint(decision.name(), decision.permitted(), decision.reason());
        }
    }
    public record Detail(UUID id, String displayNumber, UUID createdBy, String title,
            String creatorName, String description, String conditions, String status,
            UUID assignedTechnicianId, String technicianName,
            Instant startedAt, Instant endedAt, String failureReason, Instant createdAt,
            Instant updatedAt, Integer deliveryHours, Instant deliveryDeadlineAt,
            long version, List<Option> applicationOptions,
            List<Attachment> attachments, List<ActionHint> availableActions,
            UUID orderId, String orderNumber, List<TaskOrderItemService.Item> items,
            List<LineOption> lineOptions) {
        public Detail {
            applicationOptions = List.copyOf(applicationOptions);
            attachments = List.copyOf(attachments);
            availableActions = List.copyOf(availableActions);
            items = List.copyOf(items);
            lineOptions = List.copyOf(lineOptions);
        }
    }

    private final ScopedReadService reads;
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;
    private final TaskPolicy policy;
    private final TaskOrderItemService orderItems;

    public TaskDetailService(ScopedReadService reads, JdbcTemplate jdbc,
            AuthorizationPolicy authorization, TaskPolicy policy,
            TaskOrderItemService orderItems) {
        this.reads = reads;
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.policy = policy;
        this.orderItems = orderItems;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail get(UUID id) {
        TaskPolicy.Facts facts = reads.task(id); // Scope first; inaccessible IDs look absent.
        List<Attachment> files = jdbc.query("SELECT f.id,a.kind,a.position,f.original_name,"
                + "f.byte_size,f.mime_classification,a.order_line_id,"
                + "l.name_snapshot,l.width_cm,l.length_cm,f.task_expires_at,"
                + "(f.task_expires_at<=clock_timestamp() OR f.purged_at IS NOT NULL) "
                + "FROM task_attachment a "
                + "JOIN file_object f ON f.id=a.file_id "
                + "LEFT JOIN order_line l ON l.id=a.order_line_id WHERE a.task_id=? "
                + "ORDER BY a.position", (row, index) -> new Attachment(
                        row.getObject(1, UUID.class), row.getString(2), row.getInt(3),
                        row.getString(4), row.getObject(7) == null ? row.getString(4)
                                : TaskItemFilename.forItem(row.getString(8),
                                        row.getBigDecimal(9), row.getBigDecimal(10),
                                        row.getString(4)),
                        row.getLong(5), row.getString(6),
                        row.getObject(7, UUID.class), row.getTimestamp(11).toInstant(),
                        row.getBoolean(12)), id);
        List<Option> options = jdbc.query("SELECT option_code,label_snapshot "
                + "FROM task_application_option WHERE task_id=? ORDER BY option_code",
                (row, index) -> new Option(row.getString(1), row.getString(2)), id);
        List<LineOption> lineOptions = jdbc.query("SELECT order_line_id,option_code,label_snapshot "
                + "FROM task_line_application_option WHERE task_id=? "
                + "ORDER BY order_line_id,option_code", (row, index) -> new LineOption(
                row.getObject(1, UUID.class), row.getString(2), row.getString(3)), id);
        List<TaskOrderItemService.Item> items = orderItems.forTask(id);
        var actor = authorization.currentActor();
        // Advertise only released actions; all remain independently guarded at command time.
        List<ActionHint> actions = List.of(TaskPolicy.Action.UPDATE, TaskPolicy.Action.DELETE,
                TaskPolicy.Action.START, TaskPolicy.Action.COMPLETE, TaskPolicy.Action.FAIL)
                .stream().map(action -> ActionHint.from(
                        policy.decide(actor, facts, action, facts.version()))).toList();
        List<Detail> found = jdbc.query("SELECT t.id,t.display_number,t.created_by,t.title,"
                + "creator.display_name AS creator_name,t.description,t.conditions,t.status,"
                + "t.assigned_technician_id,technician.display_name AS technician_name,"
                + "t.started_at,t.ended_at,t.failure_reason,t.created_at,t.updated_at,"
                + "t.delivery_hours,t.delivery_deadline_at,t.version "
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
                        row.getTimestamp(15).toInstant(), (Integer) row.getObject(16),
                        row.getTimestamp(17) == null ? null : row.getTimestamp(17).toInstant(),
                        row.getLong(18), options, files,
                        actions, items.isEmpty() ? null : items.getFirst().orderId(),
                        items.isEmpty() ? null : items.getFirst().orderNumber(), items,
                        lineOptions), id);
        if (found.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                "لم يتم العثور على المورد المطلوب.");
        return found.getFirst();
    }
}
