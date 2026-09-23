package com.rowad.operations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class HostStatusReaderTests {
    @TempDir Path directory;
    private static final Instant NOW = Instant.parse("2026-09-23T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test void acceptsOnlyBoundedCurrentLocalMeasurementsAndOperatorClockCodes()
            throws Exception {
        Path file = directory.resolve("rowad-host-status.properties");
        Files.writeString(file, "schemaVersion=1\ncheckedAtUtc=2026-09-23T11:59:00Z\n"
                + "diskTotalBytes=1000\ndiskUsableBytes=90\nclockState=BACKWARDS\n");
        HostStatusReader reader = new HostStatusReader(file.toString(), CLOCK);
        var current = reader.read();
        assertTrue(current.current());
        assertEquals("BACKWARDS", current.clockState());
        assertEquals(90, current.diskUsableBytes());

        Files.writeString(file, "schemaVersion=1\ncheckedAtUtc=2026-09-22T08:00:00Z\n"
                + "diskTotalBytes=1000\ndiskUsableBytes=90\nclockState=PASSED\n");
        assertEquals("STALE", reader.read().availability());
        Files.writeString(file, "schemaVersion=1\ncheckedAtUtc=2026-09-23T11:59:00Z\n"
                + "diskTotalBytes=1000\ndiskUsableBytes=90\nclockState=PASSED\n"
                + "secretPath=C:/private\n");
        assertEquals("UNAVAILABLE", reader.read().availability());
        assertEquals("NOT_CONFIGURED", new HostStatusReader("", CLOCK).read().availability());
    }

    @Test void rejectsFutureOrImpossibleMeasurementsWithoutExposingTheirContents()
            throws Exception {
        Path file = directory.resolve("rowad-host-status.properties");
        HostStatusReader reader = new HostStatusReader(file.toString(), CLOCK);
        Files.writeString(file, "schemaVersion=1\ncheckedAtUtc=2026-09-23T12:03:00Z\n"
                + "diskTotalBytes=1000\ndiskUsableBytes=90\nclockState=PASSED\n");
        assertEquals("UNAVAILABLE", reader.read().availability());
        Files.writeString(file, "schemaVersion=1\ncheckedAtUtc=2026-09-23T11:59:00Z\n"
                + "diskTotalBytes=1000\ndiskUsableBytes=1001\nclockState=PASSED\n");
        assertEquals("UNAVAILABLE", reader.read().availability());
    }
}
