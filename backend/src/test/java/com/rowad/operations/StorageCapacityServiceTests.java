package com.rowad.operations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.Mockito.*;

import static org.junit.jupiter.api.Assertions.*;

class StorageCapacityServiceTests {
    @TempDir Path directory;
    private static final long TOTAL = 1_000_000_000_000L;
    private final AtomicReference<StorageCapacityService.Measurement> measured =
            new AtomicReference<>(measurement(300_000_000_000L, 1_000_000_000L));
    private final StorageCapacityService capacity = new StorageCapacityService(measured::get,
            50_000_000_000L, 21_474_836_480L, 10_737_418_240L, 1_048_576L);

    @Test void tracksStagedFinalDatabaseAndWarnsAtEightyAndNinetyPercent() {
        var normal = capacity.snapshot();
        assertEquals(StorageCapacityService.Level.NORMAL, normal.level());
        assertEquals(123L, normal.stagedBytes());
        assertEquals(456L, normal.finalizedBytes());
        measured.set(measurement(200_000_000_000L, 1_000_000_000L));
        assertEquals(StorageCapacityService.Level.WARNING, capacity.snapshot().level());
        assertTrue(capacity.uploadView().messageAr().contains("٨٠٪"));
        measured.set(measurement(100_000_000_000L, 1_000_000_000L));
        assertEquals(StorageCapacityService.Level.CRITICAL, capacity.snapshot().level());
        assertTrue(capacity.uploadView().messageAr().contains("٩٠٪"));
    }

    @Test void stopsBeforeHostFloorAndDoesNotDeleteOrChangeMeasurements() {
        measured.set(measurement(71_600_000_000L, 1_000_000_000L));
        var state = capacity.snapshot();
        assertEquals(StorageCapacityService.Level.BLOCKED, state.level());
        assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                capacity::requireNewUpload).code());
        assertEquals(123L, capacity.snapshot().stagedBytes());
        assertEquals(456L, capacity.snapshot().finalizedBytes());
    }

    @Test void databaseBudgetWarnsAndThenBlocksWithoutAssumingSharedFreeSpace() {
        measured.set(measurement(300_000_000_000L, 8_600_000_000L));
        assertEquals(StorageCapacityService.Level.WARNING, capacity.snapshot().level());
        measured.set(measurement(300_000_000_000L, 9_700_000_000L));
        assertEquals(StorageCapacityService.Level.CRITICAL, capacity.snapshot().level());
        measured.set(measurement(300_000_000_000L, 10_737_000_000L));
        assertEquals(StorageCapacityService.Level.BLOCKED, capacity.snapshot().level());
    }

    @Test void separateHostAndUploadVolumeBothContributeToWarningsAndReserve() {
        measured.set(new StorageCapacityService.Measurement(TOTAL, 300_000_000_000L,
                TOTAL, 100_000_000_000L, 123, 456, 1_000_000_000L));
        assertEquals(StorageCapacityService.Level.CRITICAL, capacity.snapshot().level());
        measured.set(new StorageCapacityService.Measurement(TOTAL, 300_000_000_000L,
                TOTAL, 70_000_000_000L, 123, 456, 1_000_000_000L));
        assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                capacity::requireNewUpload).code());
    }

    @Test void unknownOrInvalidMeasurementFailsClosed() {
        StorageCapacityService unavailable = new StorageCapacityService(() -> {
            throw new IOException("simulated disk check failure");
        }, 1, 1, 100, 1);
        assertEquals(StorageCapacityService.Level.BLOCKED, unavailable.snapshot().level());
        assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                unavailable::requireNewUpload).code());
        measured.set(new StorageCapacityService.Measurement(TOTAL, TOTAL + 1, 0, 0, 0));
        assertEquals(StorageCapacityService.Level.BLOCKED, capacity.snapshot().level());
    }

    @Test void configuredButStaleHostCheckBlocksUploadsWithoutDeletingFiles() throws Exception {
        Path manifest = directory.resolve("rowad-host-status.properties");
        Files.writeString(manifest, "schemaVersion=1\ncheckedAtUtc=2026-09-21T00:00:00Z\n"
                + "diskTotalBytes=1000000000000\ndiskUsableBytes=300000000000\n"
                + "clockState=PASSED\n");
        Path retained = directory.resolve("retained-design.bin");
        Files.writeString(retained, "retain");
        Clock fixed = Clock.fixed(Instant.parse("2026-09-23T12:00:00Z"), ZoneOffset.UTC);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        StorageCapacityService guarded = new StorageCapacityService(directory.toString(),
                1, 1, 1_000_000, 1, jdbc,
                new HostStatusReader(manifest.toString(), fixed));
        assertEquals(StorageCapacityService.Level.BLOCKED, guarded.snapshot().level());
        assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                guarded::requireNewUpload).code());
        assertEquals("retain", Files.readString(retained));
    }

    private static StorageCapacityService.Measurement measurement(long free, long db) {
        return new StorageCapacityService.Measurement(TOTAL, free, 123, 456, db);
    }
}
