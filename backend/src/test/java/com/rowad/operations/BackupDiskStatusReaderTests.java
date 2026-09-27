package com.rowad.operations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class BackupDiskStatusReaderTests {
    @TempDir Path directory;
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-09-27T12:00:00Z"), ZoneOffset.UTC);

    @Test void readsActualPartitionCapacityAndReservedBackupHeadroom() throws Exception {
        Path file = directory.resolve("rowad-backup-disk.properties");
        Files.writeString(file, status("2026-09-27T11:45:00Z", "C:",
                "1000000000000", "400000000000", "328525163520"));
        var status = new BackupDiskStatusReader(file.toString(), CLOCK).read();
        assertEquals("CURRENT", status.availability());
        assertEquals("C:", status.partition());
        assertEquals(1_000_000_000_000L, status.totalBytes());
        assertEquals(400_000_000_000L, status.freeBytes());
        assertEquals(328_525_163_520L, status.availableForBackupBytes());
        Files.writeString(file, status("2026-09-27T10:00:00Z", "C:",
                "1000000000000", "400000000000", "328525163520"));
        assertEquals("STALE", new BackupDiskStatusReader(file.toString(), CLOCK)
                .read().availability());
    }

    @Test void neverReportsUnknownOrImpossibleValuesAsBackupSpace() throws Exception {
        Path file = directory.resolve("rowad-backup-disk.properties");
        var reader = new BackupDiskStatusReader(file.toString(), CLOCK);
        assertEquals("UNAVAILABLE", reader.read().availability());
        Files.writeString(file, status("2026-09-27T11:45:00Z", "C:", "100", "90", "91"));
        assertEquals("UNAVAILABLE", reader.read().availability());
        Files.writeString(file, status("2026-09-27T11:45:00Z", "C:", "100", "90", "80")
                + "repositoryPath=C:/private\n");
        assertEquals("UNAVAILABLE", reader.read().availability());
        Files.writeString(file, status("2026-09-27T12:03:00Z", "C:", "100", "90", "80"));
        assertEquals("UNAVAILABLE", reader.read().availability());
        assertEquals("NOT_CONFIGURED", new BackupDiskStatusReader("", CLOCK)
                .read().availability());
    }

    private static String status(String at, String partition, String total, String free,
            String available) {
        return "schemaVersion=1\nmeasuredAtUtc=" + at + "\npartition=" + partition
                + "\ntotalBytes=" + total + "\nfreeBytes=" + free
                + "\navailableForBackupBytes=" + available + "\n";
    }
}
