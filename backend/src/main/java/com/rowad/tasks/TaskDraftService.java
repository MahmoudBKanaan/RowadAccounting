package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyCommandGuard;
import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventEnvelope;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.IdempotencyService;
import com.rowad.tasks.files.TaskAttachmentService;
import com.rowad.tasks.files.FileCleanupWorker;
import com.rowad.tasks.files.TemporaryUploadService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Draft-only task commands; attachment binding shares each task's commit and row lock. */
@Service
public class TaskDraftService {
    public record LineOptions(UUID orderLineId, List<String> optionCodes) {}
    public record Draft(String title, String description, String conditions,
            List<String> optionCodes, List<TaskAttachmentService.Selection> attachments,
            UUID orderId, List<UUID> orderLineIds, Integer deliveryHours,
            List<LineOptions> lineOptions) {
        public Draft(String title, String description, String conditions,
                List<String> optionCodes, List<TaskAttachmentService.Selection> attachments,
                UUID orderId, List<UUID> orderLineIds, Integer deliveryHours) {
            this(title, description, conditions, optionCodes, attachments,
                    orderId, orderLineIds, deliveryHours, List.of());
        }
        public Draft(String title, String description, String conditions,
                List<String> optionCodes, List<TaskAttachmentService.Selection> attachments,
                UUID orderId, List<UUID> orderLineIds) {
            this(title, description, conditions, optionCodes, attachments,
                    orderId, orderLineIds, null);
        }
        public Draft(String title, String description, String conditions,
                List<String> optionCodes, List<TaskAttachmentService.Selection> attachments) {
            this(title, description, conditions, optionCodes, attachments, null, List.of(), null);
        }
    }
    public record Saved(UUID id, String displayNumber, long version) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutations;
    private final PolicyCommandGuard guard;
    private final TaskNumberService numbers;
    private final TaskAttachmentService attachments;
    private final FileCleanupWorker cleanup;
    private final TemporaryUploadService uploads;
    private final IdempotencyService commands;
    private final DomainEventWriter events;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public TaskDraftService(JdbcTemplate jdbc, Clock clock, AuthorizationPolicy authorization,
            BusinessMutationInterceptor mutations, PolicyCommandGuard guard,
            TaskNumberService numbers, TaskAttachmentService attachments,
            FileCleanupWorker cleanup,
            TemporaryUploadService uploads, IdempotencyService commands,
            DomainEventWriter events, ObjectMapper json, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.authorization = authorization;
        this.mutations = mutations;
        this.guard = guard;
        this.numbers = numbers;
        this.attachments = attachments;
        this.cleanup = cleanup;
        this.uploads = uploads;
        this.commands = commands;
        this.events = events;
        this.json = json;
        this.transactions = transactions;
    }

    public CommandResult create(Draft raw, String idempotencyKey) {
        Draft draft = validate(raw);
        if (draft.orderId() != null && (!draft.optionCodes().isEmpty()
                || draft.attachments().stream().anyMatch(file -> file.orderLineId() == null))) {
            throw BusinessRuleException.invalidInput("TASK_ITEM_RESOURCES_REQUIRED",
                    "اربط خيارات التطبيق وكل ملف ببند الطلب المحدد.");
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("title", draft.title());
        request.put("description", draft.description());
        request.put("conditions", draft.conditions());
        request.put("optionCodes", draft.optionCodes());
        request.put("orderId", draft.orderId());
        request.put("orderLineIds", draft.orderLineIds());
        request.put("deliveryHours", draft.deliveryHours());
        List<Map<String, Object>> lineOptionRequest = new ArrayList<>();
        for (LineOptions line : draft.lineOptions()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderLineId", line.orderLineId());
            item.put("optionCodes", line.optionCodes());
            lineOptionRequest.add(item);
        }
        request.put("lineOptions", lineOptionRequest);
        List<Map<String, Object>> attachmentRequest = new ArrayList<>();
        for (TaskAttachmentService.Selection choice : draft.attachments()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("uploadId", choice.uploadId());
            item.put("retainedFileId", choice.retainedFileId());
            item.put("kind", choice.kind() == null ? null : choice.kind().name());
            item.put("position", choice.position());
            item.put("orderLineId", choice.orderLineId());
            attachmentRequest.add(item);
        }
        request.put("attachments", attachmentRequest);
        try { return commands.execute(CommandOperation.TASKS_CREATE, idempotencyKey, null, request,
                actor -> authorization.requireGrant(actor, "tasks.create"), () -> {
                    prepareUploads(draft);
                    UUID actorId = authorization.currentActor().id();
                    if (draft.orderId() != null) requireAvailableOrderLines(draft, actorId);
                    UUID taskId = UUID.randomUUID();
                    long number = numbers.allocateForNewTask();
                    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
                    jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,"
                            + "description,conditions,status,created_at,updated_at,version,"
                            + "delivery_hours,delivery_deadline_at) "
                            + "VALUES (?,?,?,?,?,?,'CREATED',?,?,0,?,?)", taskId, number,
                            actorId, draft.title(), draft.description(), draft.conditions(),
                            Timestamp.from(now), Timestamp.from(now), draft.deliveryHours(),
                            deadline(now, draft.deliveryHours()));
                    for (int index = 0; index < draft.orderLineIds().size(); index++) {
                        jdbc.update("INSERT INTO task_order_line(task_id,order_line_id,position) "
                                + "VALUES (?,?,?)", taskId, draft.orderLineIds().get(index),
                                index + 1);
                    }
                    replaceOptions(taskId, draft.optionCodes());
                    replaceLineOptions(taskId, draft.lineOptions());
                    attachments.replace(taskId, actorId, draft.attachments());
                    events.write(DomainEventWriter.Type.TASK_CREATED, taskId, 0, actorId,
                            EventEnvelope.RecipientScope.OWNER, null, null);
                    UUID technicianRole = jdbc.queryForObject(
                            "SELECT id FROM app_role WHERE code = 'TECHNICIAN'", UUID.class);
                    events.write(DomainEventWriter.Type.TASK_CREATED, taskId, 0, actorId,
                            EventEnvelope.RecipientScope.ROLE, null, technicianRole);
                    Saved saved = new Saved(taskId, format(number), 0);
                    return new CommandResult(201, taskId, "/api/v1/tasks/" + taskId,
                            json.writeValueAsString(saved));
                });
        } catch (DuplicateKeyException alreadyAssigned) {
            throw BusinessRuleException.conflict("TASK_ORDER_ITEM_ASSIGNED",
                    "أُنشئت مهمة لهذا البند مسبقاً. حدّث الطلب واختر بنداً متاحاً.");
        }
    }

    public Saved update(UUID taskId, long expectedVersion, Draft raw) {
        Draft draft = validate(raw);
        if (taskId == null || expectedVersion < 0) throw invalid();
        authorization.requireGrant(authorization.currentActor(), "tasks.update.own");
        // Reject an already claimed task before inspecting/finalizing an upload
        // that a previous successful edit may have consumed. The final locked
        // check below still handles a technician claiming during preparation.
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            guard.requireTask(taskId, TaskPolicy.Action.UPDATE, expectedVersion);
        });
        // Finalization completes before the parent lock; a technician may claim
        // during upload, so the locked state/version check must happen afterward.
        prepareUploads(draft);
        return transactions.execute(status -> updateLocked(taskId, expectedVersion, draft));
    }

    public void delete(UUID taskId, long expectedVersion) {
        if (taskId == null || expectedVersion < 0) throw invalid();
        authorization.requireGrant(authorization.currentActor(), "tasks.delete.own");
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            TaskPolicy.Facts locked = guard.requireTask(taskId, TaskPolicy.Action.DELETE,
                    expectedVersion);
            cleanup.queueTaskFiles(taskId);
            int changed = jdbc.update("DELETE FROM production_task "
                    + "WHERE id=? AND version=? AND status='CREATED'", taskId, expectedVersion);
            if (changed != 1) throw BusinessRuleException.conflict("TASK_STALE_VERSION",
                    "تغيرت المهمة منذ فتحها. حدّث الصفحة وحاول مجدداً.");
            events.write(DomainEventWriter.Type.TASK_DELETED, taskId,
                    locked.version(), locked.createdBy(), EventEnvelope.RecipientScope.OWNER,
                    null, null);
        });
    }

    private Saved updateLocked(UUID taskId, long expectedVersion, Draft draft) {
        mutations.admit();
        // This parent lock is retained until commit and serializes task claiming with binding.
        TaskPolicy.Facts locked = guard.requireTask(taskId, TaskPolicy.Action.UPDATE,
                expectedVersion);
        requireSameOrderLines(taskId, draft);
        requirePreservedLegacyResources(taskId, draft);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant createdAt = jdbc.queryForObject(
                "SELECT created_at FROM production_task WHERE id=?", (row, index) ->
                        row.getTimestamp(1).toInstant(), taskId);
        int changed = jdbc.update("UPDATE production_task SET title=?,description=?,conditions=?,"
                + "delivery_hours=COALESCE(?,delivery_hours),"
                + "delivery_deadline_at=COALESCE(?,delivery_deadline_at),"
                + "updated_at=?,version=version+1 "
                + "WHERE id=? AND version=? AND status='CREATED'",
                draft.title(), draft.description(), draft.conditions(), draft.deliveryHours(),
                deadline(createdAt, draft.deliveryHours()), Timestamp.from(now), taskId,
                expectedVersion);
        if (changed != 1) throw BusinessRuleException.conflict("TASK_STALE_VERSION",
                "تغيرت المهمة منذ فتحها. حدّث الصفحة وحاول مجدداً.");
        replaceOptions(taskId, draft.optionCodes());
        replaceLineOptions(taskId, draft.lineOptions());
        attachments.replace(taskId, locked.createdBy(), draft.attachments());
        events.write(DomainEventWriter.Type.TASK_UPDATED, taskId, expectedVersion + 1,
                locked.createdBy(), EventEnvelope.RecipientScope.OWNER, null, null);
        String display = jdbc.queryForObject("SELECT display_number FROM production_task WHERE id=?",
                String.class, taskId);
        return new Saved(taskId, display, expectedVersion + 1);
    }

    private void prepareUploads(Draft draft) {
        for (TaskAttachmentService.Selection attachment : draft.attachments()) {
            if (attachment.uploadId() != null) uploads.finalize(attachment.uploadId());
        }
    }

    private void requireAvailableOrderLines(Draft draft, UUID actorId) {
        List<String> orders = jdbc.query("SELECT status FROM sales_order WHERE id=? "
                + "AND created_by=? FOR UPDATE", (row, index) -> row.getString(1),
                draft.orderId(), actorId);
        if (orders.isEmpty()) throw BusinessRuleException.notFound("TASK_ORDER_NOT_FOUND",
                "الطلب غير متاح لهذا المستخدم.");
        TaskOrderPaymentPolicy.requireEligible(orders.getFirst());
        for (UUID lineId : draft.orderLineIds()) {
            Integer available = jdbc.queryForObject("SELECT count(*) FROM order_line l "
                    + "WHERE l.id=? AND l.order_id=? AND NOT EXISTS "
                    + "(SELECT 1 FROM task_order_line_claim claim WHERE claim.order_line_id=l.id)",
                    Integer.class, lineId, draft.orderId());
            if (available == null || available != 1) throw BusinessRuleException.conflict(
                    "TASK_ORDER_ITEM_UNAVAILABLE",
                    "بند الطلب غير موجود أو استُخدم في مهمة أخرى. حدّث الطلب.");
        }
    }

    private void requireSameOrderLines(UUID taskId, Draft draft) {
        List<UUID> saved = jdbc.query("SELECT order_line_id FROM task_order_line "
                + "WHERE task_id=? ORDER BY position", (row, index) ->
                row.getObject(1, UUID.class), taskId);
        if (saved.isEmpty()) {
            if (draft.orderId() == null && draft.orderLineIds().isEmpty()) return;
        } else {
            UUID savedOrder = jdbc.queryForObject("SELECT l.order_id FROM task_order_line link "
                    + "JOIN order_line l ON l.id=link.order_line_id WHERE link.task_id=? "
                    + "ORDER BY link.position LIMIT 1", UUID.class, taskId);
            if (savedOrder.equals(draft.orderId()) && saved.equals(draft.orderLineIds())) return;
        }
        throw BusinessRuleException.conflict("TASK_ORDER_ITEMS_IMMUTABLE",
                "لا يمكن تغيير بنود الطلب المرتبطة بالمهمة بعد إنشائها.");
    }

    private void requirePreservedLegacyResources(UUID taskId, Draft draft) {
        if (draft.orderId() == null) return;
        Set<String> legacyOptions = new HashSet<>(jdbc.query("SELECT option_code "
                + "FROM task_application_option WHERE task_id=?",
                (row, index) -> row.getString(1), taskId));
        if (!legacyOptions.containsAll(draft.optionCodes())) {
            throw BusinessRuleException.invalidInput("TASK_ITEM_RESOURCES_REQUIRED",
                    "أضف خيارات التطبيق الجديدة إلى بند الطلب لا إلى المهمة عامة.");
        }
        Set<UUID> legacyFiles = new HashSet<>(jdbc.query("SELECT file_id "
                + "FROM task_attachment WHERE task_id=? AND order_line_id IS NULL",
                (row, index) -> row.getObject(1, UUID.class), taskId));
        for (TaskAttachmentService.Selection file : draft.attachments()) {
            if (file.orderLineId() == null && (file.retainedFileId() == null
                    || !legacyFiles.contains(file.retainedFileId()))) {
                throw BusinessRuleException.invalidInput("TASK_ITEM_RESOURCES_REQUIRED",
                        "أضف الملفات الجديدة إلى بند الطلب لا إلى المهمة عامة.");
            }
        }
    }

    private void replaceOptions(UUID taskId, List<String> codes) {
        Set<String> existing = new HashSet<>(jdbc.query("SELECT option_code "
                + "FROM task_application_option WHERE task_id=?",
                (row, index) -> row.getString(1), taskId));
        Set<String> selected = new HashSet<>(codes);
        for (String oldCode : existing) {
            if (!selected.contains(oldCode)) {
                jdbc.update("DELETE FROM task_application_option WHERE task_id=? "
                        + "AND option_code=?", taskId, oldCode);
            }
        }
        for (String code : codes) {
            if (existing.contains(code)) continue; // Retain the original Arabic label snapshot.
            int added = jdbc.update("INSERT INTO task_application_option(task_id,option_code,"
                    + "label_snapshot) SELECT ?,code,name_ar FROM application_option "
                    + "WHERE code=? AND active=true", taskId, code);
            if (added != 1) throw BusinessRuleException.invalidInput("TASK_OPTION_INVALID",
                    "خيار التطبيق المحدد غير متاح حالياً.");
        }
    }

    private void replaceLineOptions(UUID taskId, List<LineOptions> selections) {
        record Key(UUID lineId, String code) {}
        Set<Key> existing = new HashSet<>(jdbc.query("SELECT order_line_id,option_code "
                + "FROM task_line_application_option WHERE task_id=?", (row, index) ->
                new Key(row.getObject(1, UUID.class), row.getString(2)), taskId));
        Set<Key> selected = new HashSet<>();
        for (LineOptions line : selections) {
            for (String code : line.optionCodes()) selected.add(new Key(line.orderLineId(), code));
        }
        for (Key old : existing) {
            if (!selected.contains(old)) jdbc.update("DELETE FROM task_line_application_option "
                    + "WHERE task_id=? AND order_line_id=? AND option_code=?",
                    taskId, old.lineId(), old.code());
        }
        for (Key key : selected) {
            if (existing.contains(key)) continue;
            int added = jdbc.update("INSERT INTO task_line_application_option"
                    + "(task_id,order_line_id,option_code,label_snapshot) "
                    + "SELECT ?,?,code,name_ar FROM application_option "
                    + "WHERE code=? AND active=true", taskId, key.lineId(), key.code());
            if (added != 1) throw BusinessRuleException.invalidInput("TASK_OPTION_INVALID",
                    "خيار التطبيق المحدد غير متاح حالياً.");
        }
    }

    private static Draft validate(Draft draft) {
        if (draft == null || draft.attachments() == null || draft.optionCodes() == null
                || draft.orderLineIds() == null || draft.lineOptions() == null) {
            throw invalid();
        }
        String title = text(draft.title(), 200, true);
        String description = text(draft.description(), 5000, false);
        String conditions = text(draft.conditions(), 2000, false);
        Set<String> options = new HashSet<>();
        for (String code : draft.optionCodes()) {
            if (code == null || !code.matches("[A-Z][A-Z0-9_]{0,31}") || !options.add(code)) {
                throw BusinessRuleException.invalidInput("TASK_OPTION_INVALID",
                        "خيار التطبيق غير صالح أو مكرر.");
            }
        }
        TaskAttachmentService.validateSelections(draft.attachments());
        if (draft.orderId() == null && !draft.orderLineIds().isEmpty()
                || draft.orderId() != null && (draft.orderLineIds().isEmpty()
                || draft.orderLineIds().size() > 100
                || draft.orderLineIds().stream().anyMatch(java.util.Objects::isNull)
                || new HashSet<>(draft.orderLineIds()).size() != draft.orderLineIds().size())) {
            throw BusinessRuleException.invalidInput("TASK_ORDER_ITEMS_INVALID",
                    "اختر بنوداً غير مكررة من طلب واحد.");
        }
        Set<UUID> selectedLines = new HashSet<>(draft.orderLineIds());
        Set<UUID> optionLines = new HashSet<>();
        for (LineOptions line : draft.lineOptions()) {
            if (line == null || line.orderLineId() == null || line.optionCodes() == null
                    || !selectedLines.contains(line.orderLineId())
                    || !optionLines.add(line.orderLineId())) {
                throw BusinessRuleException.invalidInput("TASK_LINE_OPTIONS_INVALID",
                        "خيارات التطبيق مرتبطة ببند غير محدد أو مكررة.");
            }
            Set<String> codes = new HashSet<>();
            for (String code : line.optionCodes()) {
                if (code == null || !code.matches("[A-Z][A-Z0-9_]{0,31}")
                        || !codes.add(code)) {
                    throw BusinessRuleException.invalidInput("TASK_LINE_OPTIONS_INVALID",
                            "خيار التطبيق للبند غير صالح أو مكرر.");
                }
            }
        }
        for (TaskAttachmentService.Selection file : draft.attachments()) {
            if (file.orderLineId() != null && !selectedLines.contains(file.orderLineId())) {
                throw BusinessRuleException.invalidInput("TASK_ATTACHMENT_LINE_INVALID",
                        "الملف مرتبط ببند غير محدد للمهمة.");
            }
        }
        if (draft.deliveryHours() != null && (draft.deliveryHours() < 1
                || draft.deliveryHours() > 8760)) {
            throw BusinessRuleException.invalidInput("TASK_DELIVERY_HOURS_INVALID",
                    "مهلة التسليم يجب أن تكون عدداً صحيحاً بين ١ و٨٧٦٠ ساعة.");
        }
        return new Draft(title, description, conditions, List.copyOf(draft.optionCodes()),
                List.copyOf(draft.attachments()), draft.orderId(),
                List.copyOf(draft.orderLineIds()), draft.deliveryHours(),
                List.copyOf(draft.lineOptions()));
    }

    private static Timestamp deadline(Instant createdAt, Integer hours) {
        return hours == null ? null : Timestamp.from(createdAt.plus(hours, ChronoUnit.HOURS));
    }

    private static String text(String raw, int max, boolean required) {
        if (raw == null || raw.isBlank()) {
            if (required) throw invalid();
            return null;
        }
        String value = raw.strip();
        if (value.codePointCount(0, value.length()) > max || value.codePoints().anyMatch(cp ->
                Character.isISOControl(cp)
                        || cp <= 0xffff && Character.isSurrogate((char) cp)
                        || cp >= 0x202a && cp <= 0x202e
                        || cp >= 0x2066 && cp <= 0x2069)) throw invalid();
        return value;
    }

    private static String format(long number) {
        return "T-%08d".formatted(number);
    }

    private static BusinessRuleException invalid() {
        return BusinessRuleException.invalidInput("TASK_INPUT_INVALID",
                "تحقق من عنوان المهمة ووصفها وشروطها.");
    }
}
