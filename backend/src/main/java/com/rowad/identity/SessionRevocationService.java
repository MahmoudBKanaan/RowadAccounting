package com.rowad.identity;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Invalidates every session version and cancels registered long-lived responses. */
@Service
public final class SessionRevocationService {
    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<UUID, Set<Runnable>> activeResponses = new ConcurrentHashMap<>();

    public SessionRevocationService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean isCurrent(SessionActor actor) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM app_user WHERE id = ? AND active = true "
                        + "AND auth_version = ?)", Boolean.class, actor.userId(), actor.authVersion()));
    }

    /** Call in the same transaction as the credential, active flag or grant change. */
    public void revoke(UUID userId) {
        jdbc.update("UPDATE app_user SET auth_version = auth_version + 1, "
                + "version = version + 1, updated_at = clock_timestamp() WHERE id = ?", userId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { closeActive(userId); }
            });
        } else {
            closeActive(userId);
        }
    }

    /** SSE and streaming-download code must register a cancellation callback before sending data. */
    public AutoCloseable register(SessionActor actor, Runnable cancel) {
        if (!isCurrent(actor)) throw new IllegalStateException("Rowad session revoked");
        activeResponses.computeIfAbsent(actor.userId(), ignored -> ConcurrentHashMap.newKeySet())
                .add(cancel);
        if (!isCurrent(actor)) {
            unregister(actor.userId(), cancel);
            cancel.run();
            throw new IllegalStateException("Rowad session revoked");
        }
        return () -> unregister(actor.userId(), cancel);
    }

    private void unregister(UUID userId, Runnable cancel) {
        Set<Runnable> callbacks = activeResponses.get(userId);
        if (callbacks != null) {
            callbacks.remove(cancel);
            if (callbacks.isEmpty()) activeResponses.remove(userId, callbacks);
        }
    }

    private void closeActive(UUID userId) {
        Set<Runnable> callbacks = activeResponses.remove(userId);
        if (callbacks == null) return;
        for (Runnable callback : callbacks) {
            try { callback.run(); }
            catch (RuntimeException ignored) { /* one broken stream cannot block other revocations */ }
        }
    }
}
