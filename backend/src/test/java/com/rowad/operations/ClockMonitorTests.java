package com.rowad.operations;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClockMonitorTests {
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> value;

        MutableClock(Instant start) { value = new AtomicReference<>(start); }
        void set(Instant next) { value.set(next); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return value.get(); }
    }

    @Test
    void backwardsHostClockIsSurfacedWithoutReducingHighWatermark() {
        Instant first = Instant.parse("2026-09-22T02:00:00Z");
        MutableClock host = new MutableClock(first);
        AtomicLong monotonic = new AtomicLong(1_000_000_000L);
        ClockMonitor monitor = new ClockMonitor(host, monotonic::get);
        assertEquals("NONE", monitor.observe().anomalyCode());
        host.set(first.minusSeconds(5));
        monotonic.addAndGet(1_000_000_000L);
        ClockMonitor.Observation anomaly = monitor.observe();
        assertEquals("HOST_CLOCK_BACKWARDS", anomaly.anomalyCode());
        assertEquals(first, anomaly.highWatermarkUtc());
        assertEquals(-5_000, anomaly.anomalyMillis());
        host.set(first.plusSeconds(1));
        monotonic.addAndGet(6_000_000_000L);
        assertEquals("HOST_CLOCK_BACKWARDS", monitor.observe().anomalyCode());
        assertEquals(first.plusSeconds(1), monitor.snapshot().highWatermarkUtc());
    }

    @Test
    void appDatabaseSkewIsReportedWithoutChangingStoredTime() {
        Instant first = Instant.parse("2026-09-22T02:00:00Z");
        ClockMonitor monitor = new ClockMonitor(new MutableClock(first), () -> 1L);
        monitor.observe();
        assertEquals("APP_DATABASE_CLOCK_SKEW",
                monitor.observeDatabaseClock(first.plusSeconds(300)).anomalyCode());
        assertEquals(first, monitor.snapshot().highWatermarkUtc());
    }
}
