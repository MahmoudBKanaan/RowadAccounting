package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventEnvelope;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.ClockMonitor;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.IdempotencyService;
import com.rowad.shared.concurrency.AtomicTaskClaimer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Starts and closes tasks through durable, assignee-bound commands. */
@Service
public class TaskExecutionService {
    public record Started(UUID id, String displayNumber, String status,
            UUID assignedTechnicianId, Instant startedAt, long version) {}
    public record Terminal(UUID id, String displayNumber, String status,
            UUID assignedTechnicianId, Instant startedAt, Instant endedAt,
            String failureReason, long version) {}
    private record Locked(UUID id, String displayNumber, UUID createdBy, TaskStatus status,
            UUID assignedTechnicianId, Instant startedAt, long version) {
        TaskPolicy.Facts facts() {
            return new TaskPolicy.Facts(id, createdBy, status, assignedTechnicianId, version);
        }
    }

    private final IdempotencyService commands;
    private final AuthorizationPolicy authorization;
    private final AtomicTaskClaimer claimer;
    private final JdbcTemplate jdbc;
    private final DomainEventWriter events;
    private final TaskPolicy policy;
    private final ClockMonitor clockMonitor;
    private final ObjectMapper json;

    public TaskExecutionService(IdempotencyService commands, AuthorizationPolicy authorization,
            AtomicTaskClaimer claimer, JdbcTemplate jdbc, DomainEventWriter events,
            TaskPolicy policy, ClockMonitor clockMonitor, ObjectMapper json) {
        this.commands = commands;
        this.authorization = authorization;
        this.claimer = claimer;
        this.jdbc = jdbc;
        this.events = events;
        this.policy = policy;
        this.clockMonitor = clockMonitor;
        this.json = json;
    }

    public CommandResult start(UUID taskId, String idempotencyKey) {
        return commands.execute(CommandOperation.TASKS_START, idempotencyKey, taskId,
                Map.of(), actor -> authorization.requireGrant(actor, "tasks.start"), () -> {
                    AtomicTaskClaimer.Claim claim = claimer.claim(taskId);
                    String displayNumber = jdbc.queryForObject(
                            "SELECT display_number FROM production_task WHERE id=?",
                            String.class, taskId);
                    UUID creatorId = jdbc.queryForObject(
                            "SELECT created_by FROM production_task WHERE id=?",
                            UUID.class, taskId);
                    events.write(DomainEventWriter.Type.TASK_STARTED, taskId,
                            claim.newVersion(), creatorId,
                            EventEnvelope.RecipientScope.OWNER, null, null);
                    Started started = new Started(taskId, displayNumber, "IN_PROGRESS",
                            claim.technicianId(), claim.startedAt(), claim.newVersion());
                    return new CommandResult(200, taskId, "/api/v1/tasks/" + taskId,
                            json.writeValueAsString(started));
                });
    }

    public CommandResult complete(UUID taskId, String idempotencyKey) {
        return close(taskId, idempotencyKey, TaskPolicy.Action.COMPLETE, null);
    }

    public CommandResult fail(UUID taskId, String idempotencyKey, String rawReason) {
        return close(taskId, idempotencyKey, TaskPolicy.Action.FAIL, failureReason(rawReason));
    }

    private CommandResult close(UUID taskId, String key, TaskPolicy.Action action, String reason) {
        boolean failed = action == TaskPolicy.Action.FAIL;
        String grant = failed ? "tasks.fail.assigned" : "tasks.complete.assigned";
        CommandOperation operation = failed ? CommandOperation.TASKS_FAIL
                : CommandOperation.TASKS_COMPLETE;
        Map<String, ?> request = failed ? Map.of("failureReason", reason) : Map.of();
        return commands.execute(operation, key, taskId, request,
                actor -> authorization.requireGrant(actor, grant), () -> {
                    List<Locked> found = jdbc.query("SELECT id,display_number,created_by,status,"
                            + "assigned_technician_id,started_at,version FROM production_task "
                            + "WHERE id=? FOR UPDATE", (row, index) -> new Locked(
                            row.getObject("id", UUID.class), row.getString("display_number"),
                            row.getObject("created_by", UUID.class),
                            TaskStatus.valueOf(row.getString("status")),
                            row.getObject("assigned_technician_id", UUID.class),
                            row.getTimestamp("started_at") == null ? null
                                    : row.getTimestamp("started_at").toInstant(),
                            row.getLong("version")), taskId);
                    if (found.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                            "لم يتم العثور على المورد المطلوب.");
                    Locked task = found.getFirst();
                    var actor = authorization.currentActor();
                    policy.require(actor, task.facts(), action, task.version());
                    Timestamp databaseTime = jdbc.queryForObject(
                            "SELECT clock_timestamp()", Timestamp.class);
                    if (databaseTime == null) throw new IllegalStateException("Database clock unavailable");
                    Instant endedAt = databaseTime.toInstant();
                    clockMonitor.observe();
                    clockMonitor.observeDatabaseClock(endedAt);
                    if (endedAt.isBefore(task.startedAt())) {
                        clockMonitor.observeTaskEndBeforeStart(endedAt, task.startedAt());
                        throw BusinessRuleException.unavailable("TASK_CLOCK_BACKWARDS",
                                "توقيت الخادم أسبق من بدء المهمة. تحقق من الساعة ثم أعد المحاولة.");
                    }
                    String status = failed ? "FAILED" : "COMPLETED";
                    int changed = jdbc.update("UPDATE production_task SET status=?,ended_at=?,"
                            + "failure_reason=?,updated_at=?,version=version+1 "
                            + "WHERE id=? AND status='IN_PROGRESS' AND assigned_technician_id=? "
                            + "AND version=? AND started_at<=?", status, databaseTime, reason,
                            databaseTime, taskId, actor.id(), task.version(), databaseTime);
                    if (changed != 1) throw BusinessRuleException.conflict("TASK_CLOSE_CONFLICT",
                            "تغيرت حالة المهمة. حدّث الصفحة وحاول مجدداً.");
                    events.write(failed ? DomainEventWriter.Type.TASK_FAILED
                                    : DomainEventWriter.Type.TASK_COMPLETED,
                            taskId, task.version() + 1, task.createdBy(),
                            EventEnvelope.RecipientScope.OWNER, null, null);
                    Terminal result = new Terminal(taskId, task.displayNumber(), status,
                            actor.id(), task.startedAt(), endedAt, reason, task.version() + 1);
                    return new CommandResult(200, taskId, "/api/v1/tasks/" + taskId,
                            json.writeValueAsString(result));
                });
    }

    private static String failureReason(String raw) {
        if (raw == null) throw invalidReason();
        String normalized = raw.strip();
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length()) > 2000
                || normalized.codePoints().noneMatch(Character::isLetterOrDigit)
                || normalized.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || cp <= 0xffff && Character.isSurrogate((char) cp)
                        || cp >= 0x202a && cp <= 0x202e
                        || cp >= 0x2066 && cp <= 0x2069)) throw invalidReason();
        return normalized;
    }

    private static BusinessRuleException invalidReason() {
        return BusinessRuleException.invalidInput("TASK_FAILURE_REASON_INVALID",
                "اكتب سبباً واضحاً للفشل من حرف إلى ٢٠٠٠ حرف.");
    }
}
