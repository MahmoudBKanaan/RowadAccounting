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
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Draft-only task commands; attachment binding shares each task's commit and row lock. */
@Service
public class TaskDraftService {
    public record Draft(String title, String description, String conditions,
            List<String> optionCodes, List<TaskAttachmentService.Selection> attachments) {}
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
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("title", draft.title());
        request.put("description", draft.description());
        request.put("conditions", draft.conditions());
        request.put("optionCodes", draft.optionCodes());
        List<Map<String, Object>> attachmentRequest = new ArrayList<>();
        for (TaskAttachmentService.Selection choice : draft.attachments()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("uploadId", choice.uploadId());
            item.put("retainedFileId", choice.retainedFileId());
            item.put("kind", choice.kind() == null ? null : choice.kind().name());
            item.put("position", choice.position());
            attachmentRequest.add(item);
        }
        request.put("attachments", attachmentRequest);
        return commands.execute(CommandOperation.TASKS_CREATE, idempotencyKey, null, request,
                actor -> authorization.requireGrant(actor, "tasks.create"), () -> {
                    prepareUploads(draft);
                    UUID actorId = authorization.currentActor().id();
                    UUID taskId = UUID.randomUUID();
                    long number = numbers.allocateForNewTask();
                    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
                    jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,"
                            + "description,conditions,status,created_at,updated_at,version) "
                            + "VALUES (?,?,?,?,?,?,'CREATED',?,?,0)", taskId, number,
                            actorId, draft.title(), draft.description(), draft.conditions(),
                            Timestamp.from(now), Timestamp.from(now));
                    replaceOptions(taskId, draft.optionCodes());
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
    }

    public Saved update(UUID taskId, long expectedVersion, Draft raw) {
        Draft draft = validate(raw);
        if (taskId == null || expectedVersion < 0) throw invalid();
        authorization.requireGrant(authorization.currentActor(), "tasks.update.own");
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
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int changed = jdbc.update("UPDATE production_task SET title=?,description=?,conditions=?,"
                + "updated_at=?,version=version+1 WHERE id=? AND version=? AND status='CREATED'",
                draft.title(), draft.description(), draft.conditions(), Timestamp.from(now),
                taskId, expectedVersion);
        if (changed != 1) throw BusinessRuleException.conflict("TASK_STALE_VERSION",
                "تغيرت المهمة منذ فتحها. حدّث الصفحة وحاول مجدداً.");
        replaceOptions(taskId, draft.optionCodes());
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

    private static Draft validate(Draft draft) {
        if (draft == null || draft.attachments() == null || draft.optionCodes() == null) {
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
        return new Draft(title, description, conditions, List.copyOf(draft.optionCodes()),
                List.copyOf(draft.attachments()));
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
