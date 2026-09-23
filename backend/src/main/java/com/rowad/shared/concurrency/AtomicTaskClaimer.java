package com.rowad.shared.concurrency;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.BusinessMutationInterceptor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** One guarded UPDATE; the task-start command wraps this and its event in IdempotencyService. */
@Component
public class AtomicTaskClaimer {
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutationBarrier;

    public AtomicTaskClaimer(JdbcTemplate jdbc, AuthorizationPolicy authorization,
            BusinessMutationInterceptor mutationBarrier) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.mutationBarrier = mutationBarrier;
    }

    public record Claim(UUID taskId, UUID technicianId, long newVersion, Instant startedAt) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public Claim claim(UUID taskId) {
        mutationBarrier.admit();
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        authorization.requireGrant(actor, "tasks.start");
        List<Claim> claimed = jdbc.query(
                "UPDATE production_task SET status = 'IN_PROGRESS', "
                + "assigned_technician_id = ?, started_at = clock_timestamp(), "
                + "updated_at = clock_timestamp(), version = version + 1 "
                + "WHERE id = ? AND status = 'CREATED' AND assigned_technician_id IS NULL "
                + "RETURNING id, assigned_technician_id, version, started_at",
                (row, index) -> new Claim(row.getObject("id", UUID.class),
                        row.getObject("assigned_technician_id", UUID.class), row.getLong("version"),
                        row.getTimestamp("started_at").toInstant()), actor.id(), taskId);
        if (!claimed.isEmpty()) return claimed.getFirst();
        Integer exists = jdbc.queryForObject("SELECT count(*) FROM production_task WHERE id = ?",
                Integer.class, taskId);
        if (exists == null || exists == 0) {
            throw BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
        }
        throw BusinessRuleException.conflict("TASK_ALREADY_STARTED",
                "بدأ فني آخر تنفيذ هذه المهمة. حدّث الصفحة للاطلاع على حالة المهمة.");
    }
}
