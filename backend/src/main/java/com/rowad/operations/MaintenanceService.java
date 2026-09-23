package com.rowad.operations;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable, fail-closed maintenance lease; heartbeat expiry never unlocks writes. */
@Service
public class MaintenanceService {
    private static final Logger LOG = LoggerFactory.getLogger(MaintenanceService.class);
    private static final long DRAIN_TIMEOUT_MS = 60_000;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final LocalWorkRegistry localWork;

    public MaintenanceService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            LocalWorkRegistry localWork) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.localWork = localWork;
    }

    public record Status(MaintenancePhase phase, boolean blocked, String ownerId,
            Instant heartbeatAt, Instant leaseExpiresAt, int localActiveWork) {}

    public Status status() {
        return jdbc.queryForObject("SELECT phase, business_writes_blocked, owner_id, "
                + "heartbeat_at, lease_expires_at FROM maintenance_state WHERE singleton_id = 1",
                (row, index) -> new Status(MaintenancePhase.valueOf(row.getString(1)),
                        row.getBoolean(2), row.getString(3),
                        row.getTimestamp(4) == null ? null : row.getTimestamp(4).toInstant(),
                        row.getTimestamp(5) == null ? null : row.getTimestamp(5).toInstant(),
                        localWork.activeCount()));
    }

    public UUID prepare(String ownerId) {
        if (ownerId == null || !ownerId.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("Invalid local maintenance owner");
        }
        return transactions.execute(status -> {
            String phase = jdbc.queryForObject("SELECT phase FROM maintenance_state "
                    + "WHERE singleton_id = 1 FOR UPDATE", String.class);
            if (!"IDLE".equals(phase)) throw alreadyActive();
            UUID token = UUID.randomUUID();
            int changed = jdbc.update("UPDATE maintenance_state SET phase = 'PREPARING', "
                    + "business_writes_blocked = true, lease_token = ?, owner_id = ?, "
                    + "heartbeat_at = clock_timestamp(), "
                    + "lease_expires_at = clock_timestamp() + INTERVAL '5 minutes', "
                    + "updated_at = clock_timestamp(), version = version + 1 "
                    + "WHERE singleton_id = 1 AND phase = 'IDLE'", token, ownerId);
            if (changed != 1) throw alreadyActive();
            return token;
        });
    }

    /** Only this transition reports snapshot readiness, after local work drains. */
    public Status quiesce(UUID token) {
        requireToken(token);
        try {
            if (!localWork.awaitDrained(DRAIN_TIMEOUT_MS)) {
                throw BusinessRuleException.unavailable("MAINTENANCE_DRAIN_TIMEOUT",
                        "تعذر إيقاف العمليات الجارية قبل النسخ الاحتياطي.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw BusinessRuleException.unavailable("MAINTENANCE_DRAIN_INTERRUPTED",
                    "توقف انتظار العمليات الجارية؛ ما زالت الكتابة محظورة.");
        }
        transactions.executeWithoutResult(status -> {
            requirePhaseAndToken("PREPARING", token);
            jdbc.update("UPDATE maintenance_state SET phase = 'QUIESCED', "
                    + "updated_at = clock_timestamp(), version = version + 1 "
                    + "WHERE singleton_id = 1");
        });
        return status();
    }

    public Status heartbeat(UUID token) {
        requireToken(token);
        int changed = jdbc.update("UPDATE maintenance_state SET heartbeat_at = clock_timestamp(), "
                + "lease_expires_at = clock_timestamp() + INTERVAL '5 minutes', "
                + "updated_at = clock_timestamp(), version = version + 1 "
                + "WHERE singleton_id = 1 AND phase <> 'IDLE' AND lease_token = ? "
                + "AND lease_expires_at > clock_timestamp()", token);
        if (changed != 1) throw invalidToken();
        return status();
    }

    public Status advance(UUID token, MaintenancePhase next) {
        requireToken(token);
        String prior = switch (next) {
            case SNAPSHOTTING -> "QUIESCED";
            case VERIFYING -> "SNAPSHOTTING";
            default -> throw new IllegalArgumentException("Invalid maintenance phase transition");
        };
        transactions.executeWithoutResult(status -> {
            requirePhaseAndToken(prior, token);
            jdbc.update("UPDATE maintenance_state SET phase = ?, "
                    + "updated_at = clock_timestamp(), version = version + 1 "
                    + "WHERE singleton_id = 1", next.name());
        });
        return status();
    }

    public void release(UUID token, boolean confirmedNoBackupReader) {
        requireToken(token);
        requireReaderStopped(confirmedNoBackupReader);
        int changed = jdbc.update("UPDATE maintenance_state SET phase = 'IDLE', "
                + "business_writes_blocked = false, lease_token = NULL, owner_id = NULL, "
                + "heartbeat_at = NULL, lease_expires_at = NULL, "
                + "updated_at = clock_timestamp(), version = version + 1 "
                + "WHERE singleton_id = 1 AND phase NOT IN ('IDLE', 'RECOVERY') AND lease_token = ? "
                + "AND lease_expires_at > clock_timestamp()", token);
        if (changed != 1) throw invalidToken();
    }

    /** Operator-only path after confirming the old backup reader has stopped. */
    public void controlledRecovery(boolean confirmedNoBackupReader, String reason) {
        requireReaderStopped(confirmedNoBackupReader);
        if (reason == null || !reason.matches("[A-Z][A-Z0-9_]{2,63}")) {
            throw new IllegalArgumentException("A safe recovery reason code is required");
        }
        try {
            if (!localWork.awaitDrained(DRAIN_TIMEOUT_MS)) {
                throw BusinessRuleException.unavailable("MAINTENANCE_DRAIN_TIMEOUT",
                        "ما زالت عمليات محلية جارية؛ لا يمكن إنهاء الصيانة.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw BusinessRuleException.unavailable("MAINTENANCE_DRAIN_INTERRUPTED",
                    "توقف انتظار العمليات الجارية؛ ما زالت الكتابة محظورة.");
        }
        // A restored database has no current backup reader, but RECOVERY is a
        // cutover barrier, not an expired backup lease. Only the guarded host
        // restore verification/cutover procedure may release it.
        int changed = jdbc.update("UPDATE maintenance_state SET phase = 'IDLE', "
                + "business_writes_blocked = false, lease_token = NULL, owner_id = NULL, "
                + "heartbeat_at = NULL, lease_expires_at = NULL, "
                + "updated_at = clock_timestamp(), version = version + 1 "
                + "WHERE singleton_id = 1 AND phase NOT IN ('IDLE', 'RECOVERY')");
        if (changed == 0 && status().phase() == MaintenancePhase.RECOVERY) {
            throw BusinessRuleException.conflict("RECOVERY_CUTOVER_REQUIRED",
                    "النسخة المستعادة قيد التحقق؛ لا تُفتح الكتابة إلا بإجراء الاستعادة المحمي.");
        }
        if (changed == 1) LOG.warn("Controlled maintenance recovery: reasonCode={}", reason);
    }

    private void requirePhaseAndToken(String phase, UUID token) {
        List<String> matches = jdbc.query("SELECT phase FROM maintenance_state "
                + "WHERE singleton_id = 1 AND lease_token = ? "
                + "AND lease_expires_at > clock_timestamp() FOR UPDATE",
                (row, index) -> row.getString(1), token);
        if (matches.size() != 1 || !phase.equals(matches.getFirst())) throw invalidToken();
    }

    private static void requireToken(UUID token) {
        if (token == null) throw invalidToken();
    }

    private static void requireReaderStopped(boolean confirmed) {
        if (!confirmed) throw BusinessRuleException.conflict("BACKUP_READER_UNCONFIRMED",
                "يجب تأكيد توقف قارئ النسخ الاحتياطي قبل إتاحة الكتابة.");
    }

    private static BusinessRuleException alreadyActive() {
        return BusinessRuleException.conflict("MAINTENANCE_ALREADY_ACTIVE",
                "الصيانة نشطة بالفعل؛ لا يبدأ نسخ احتياطي آخر.");
    }

    private static BusinessRuleException invalidToken() {
        return BusinessRuleException.conflict("MAINTENANCE_TOKEN_INVALID",
                "رمز جلسة الصيانة غير صالح أو لم تعد المرحلة متاحة.");
    }
}
