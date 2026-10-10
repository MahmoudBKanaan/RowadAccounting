package com.rowad.operations;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Expired completed replay envelopes only; business/provenance rows are never deleted here. */
@Component
public final class IdempotencyExpiryWorker {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final BusinessMutationInterceptor mutations;
    private final LocalWorkRegistry work;

    public IdempotencyExpiryWorker(JdbcTemplate jdbc, TransactionTemplate transactions,
            BusinessMutationInterceptor mutations, LocalWorkRegistry work) {
        this.jdbc = jdbc; this.transactions = transactions; this.mutations = mutations; this.work = work;
    }

    @Scheduled(initialDelayString = "${rowad.idempotency.cleanup-initial-ms:300000}",
            fixedDelayString = "${rowad.idempotency.cleanup-poll-ms:3600000}")
    public void scheduled() { runOnce(); }

    public int runOnce() {
        var ticket = work.tryEnter();
        if (ticket == null) return 0;
        try (ticket) {
            try {
                return transactions.execute(ignored -> {
                    mutations.admit();
                    return jdbc.update("DELETE FROM idempotency_record WHERE id IN ("
                            + "SELECT id FROM idempotency_record WHERE state='COMPLETED' "
                            + "AND expires_at<=clock_timestamp() ORDER BY expires_at,id "
                            + "LIMIT 500 FOR UPDATE SKIP LOCKED)");
                });
            } catch (BusinessRuleException unavailable) {
                if ("LOCAL_MAINTENANCE".equals(unavailable.code())) return 0;
                throw unavailable;
            }
        }
    }
}
