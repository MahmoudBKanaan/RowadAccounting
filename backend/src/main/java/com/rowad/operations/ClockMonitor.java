package com.rowad.operations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Observes host time; never modifies existing business timestamps. */
@Component
public class ClockMonitor {
    private static final Logger LOG = LoggerFactory.getLogger(ClockMonitor.class);
    private static final long SKEW_WARNING_MS = 120_000;
    private final Clock clock;
    private final LongSupplier monotonicNanos;
    private Instant lastWall;
    private long lastNanos;
    private Instant highWater;
    private String anomalyCode = "NONE";
    private Instant anomalyObservedAt;
    private long anomalyMillis;

    @Autowired
    public ClockMonitor(Clock clock) { this(clock, System::nanoTime); }

    ClockMonitor(Clock clock, LongSupplier monotonicNanos) {
        this.clock = clock;
        this.monotonicNanos = monotonicNanos;
    }

    public record Observation(Instant observedAtUtc, Instant highWatermarkUtc,
            String anomalyCode, Instant anomalyObservedAtUtc, long anomalyMillis) {}

    @Scheduled(fixedDelayString = "${rowad.clock.poll-ms:20000}")
    public void tick() { observe(); }

    public synchronized Observation observe() {
        Instant now = clock.instant();
        long nanos = monotonicNanos.getAsLong();
        if (lastWall != null) {
            long wallMillis = Duration.between(lastWall, now).toMillis();
            long elapsedMillis = Math.max(0, (nanos - lastNanos) / 1_000_000);
            if (wallMillis < 0) mark("HOST_CLOCK_BACKWARDS", now, wallMillis);
            else if (Math.abs(wallMillis - elapsedMillis) > SKEW_WARNING_MS) {
                mark("HOST_CLOCK_JUMP", now, wallMillis - elapsedMillis);
            }
        }
        lastWall = now;
        lastNanos = nanos;
        if (highWater == null || now.isAfter(highWater)) highWater = now;
        return snapshot();
    }

    public synchronized Observation observeDatabaseClock(Instant databaseNow) {
        Instant hostNow = clock.instant();
        long difference = Duration.between(hostNow, databaseNow).toMillis();
        if (Math.abs(difference) > SKEW_WARNING_MS) {
            mark("APP_DATABASE_CLOCK_SKEW", hostNow, difference);
        }
        return snapshot();
    }

    /** Surface an impossible task chronology without changing either stored instant. */
    public synchronized Observation observeTaskEndBeforeStart(Instant end, Instant start) {
        if (!end.isBefore(start)) throw new IllegalArgumentException("Task time did not regress");
        mark("TASK_END_BEFORE_START", end, Duration.between(start, end).toMillis());
        return snapshot();
    }

    public synchronized Observation snapshot() {
        return new Observation(lastWall, highWater, anomalyCode,
                anomalyObservedAt, anomalyMillis);
    }

    private void mark(String code, Instant observedAt, long differenceMillis) {
        boolean changed = !code.equals(anomalyCode);
        anomalyCode = code;
        anomalyObservedAt = observedAt;
        anomalyMillis = differenceMillis;
        if (changed) {
            LOG.warn("event=clock_anomaly code={} differenceMillis={}", code, differenceMillis);
        }
    }
}
