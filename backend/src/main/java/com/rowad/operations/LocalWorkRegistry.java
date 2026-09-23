package com.rowad.operations;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Tracks long-running local file/output/worker work across DB commits. */
@Component
public class LocalWorkRegistry {
    private final JdbcTemplate jdbc;
    private int active;

    public LocalWorkRegistry(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Ticket tryEnter() {
        synchronized (this) { active++; }
        try {
            String phase = jdbc.queryForObject("SELECT phase FROM maintenance_state "
                    + "WHERE singleton_id = 1", String.class);
            if (!"IDLE".equals(phase)) {
                leave();
                return null;
            }
            return new Ticket();
        } catch (RuntimeException failure) {
            leave();
            throw failure;
        }
    }

    public synchronized int activeCount() { return active; }

    public synchronized boolean awaitDrained(long timeoutMillis) throws InterruptedException {
        if (timeoutMillis < 0) throw new IllegalArgumentException("Negative drain timeout");
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (active > 0) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
            wait(Math.max(1, Math.min(1000, remaining / 1_000_000L)));
        }
        return true;
    }

    private synchronized void leave() {
        active--;
        if (active < 0) throw new IllegalStateException("Unbalanced local work ticket");
        notifyAll();
    }

    public final class Ticket implements AutoCloseable {
        private boolean closed;

        private Ticket() {}

        @Override
        public void close() {
            synchronized (LocalWorkRegistry.this) {
                if (closed) return;
                closed = true;
                leave();
            }
        }
    }
}
