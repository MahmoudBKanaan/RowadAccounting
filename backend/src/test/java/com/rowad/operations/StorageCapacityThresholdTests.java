package com.rowad.operations;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Byte-boundary injection, optionally using a freshly measured containing-volume size. */
class StorageCapacityThresholdTests {
    private static final long TOTAL = Long.getLong("rowad.test.volume.total", 1_000_000_000_000L);
    private static final long RESERVE = 50_000_000_000L;
    private static final long BACKUP = 21_474_836_480L;
    private static final long DATABASE = 10_737_418_240L;
    private static final long DB_FORECAST = 1_048_576L;
    private static final long FLOOR = RESERVE + BACKUP + 82_000_000L;

    private StorageCapacityService capacity(AtomicReference<StorageCapacityService.Measurement> input) {
        return new StorageCapacityService(input::get, RESERVE, BACKUP, DATABASE, DB_FORECAST);
    }

    private StorageCapacityService.Measurement measured(long hostFree, long uploadFree, long db) {
        return new StorageCapacityService.Measurement(TOTAL, hostFree, TOTAL, uploadFree, 123, 456, db);
    }

    @Test void actualVolumeSizeHasExactEightyPercentWarningBoundary() {
        long cutoff = TOTAL / 5;
        var input = new AtomicReference<>(measured(cutoff + 1, TOTAL, 0));
        var service = capacity(input);
        assertEquals(StorageCapacityService.Level.NORMAL, service.snapshot().level());
        for (long free : new long[]{cutoff, cutoff - 1}) {
            input.set(measured(free, TOTAL, 0));
            assertEquals(StorageCapacityService.Level.WARNING, service.snapshot().level());
            assertDoesNotThrow(service::requireNewUpload);
        }
    }

    @Test void actualVolumeSizeHasExactNinetyPercentCriticalBoundary() {
        long cutoff = TOTAL / 10;
        var input = new AtomicReference<>(measured(cutoff + 1, TOTAL, 0));
        var service = capacity(input);
        assertEquals(StorageCapacityService.Level.WARNING, service.snapshot().level());
        for (long free : new long[]{cutoff, cutoff - 1}) {
            input.set(measured(free, TOTAL, 0));
            assertEquals(StorageCapacityService.Level.CRITICAL, service.snapshot().level());
            assertDoesNotThrow(service::requireNewUpload);
        }
    }

    @Test void bothHostAndUploadFilesystemsRefuseAtAndBelowReserveWithoutDeleting() {
        var input = new AtomicReference<>(measured(FLOOR + 1, FLOOR + 1, 0));
        var service = capacity(input);
        assertDoesNotThrow(service::requireNewUpload);
        for (long free : new long[]{FLOOR, FLOOR - 1, 0}) {
            for (boolean lowHost : new boolean[]{true, false}) {
                var original = measured(lowHost ? free : TOTAL, lowHost ? TOTAL : free, 0);
                input.set(original);
                assertEquals(StorageCapacityService.Level.BLOCKED, service.snapshot().level());
                assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                        service::requireNewUpload).code());
                assertSame(original, input.get());
                assertEquals(123, service.snapshot().stagedBytes());
                assertEquals(456, service.snapshot().finalizedBytes());
            }
        }
    }

    @Test void lowUploadVolumeWarnsEvenWhenMeasuredHostHasPlentyOfSpace() {
        var input = new AtomicReference<>(measured(TOTAL, TOTAL / 5, 0));
        var service = capacity(input);
        assertEquals(StorageCapacityService.Level.WARNING, service.snapshot().level());
        input.set(measured(TOTAL, TOTAL / 10, 0));
        assertEquals(StorageCapacityService.Level.CRITICAL, service.snapshot().level());
    }

    @Test void databaseWarningsUseExactBudgetRatiosRegardlessOfHostFreeSpace() {
        var input = new AtomicReference<>(measured(TOTAL, TOTAL, DATABASE * 8 / 10 - 1));
        var service = capacity(input);
        assertEquals(StorageCapacityService.Level.NORMAL, service.snapshot().level());
        input.set(measured(TOTAL, TOTAL, DATABASE * 8 / 10));
        assertEquals(StorageCapacityService.Level.WARNING, service.snapshot().level());
        input.set(measured(TOTAL, TOTAL, DATABASE * 9 / 10 - 1));
        assertEquals(StorageCapacityService.Level.WARNING, service.snapshot().level());
        input.set(measured(TOTAL, TOTAL, DATABASE * 9 / 10));
        assertEquals(StorageCapacityService.Level.CRITICAL, service.snapshot().level());
    }

    @Test void databaseGrowthAllowanceRefusesBeforeTheBudgetIsConsumed() {
        var input = new AtomicReference<>(measured(TOTAL, TOTAL, DATABASE - DB_FORECAST - 1));
        var service = capacity(input);
        assertDoesNotThrow(service::requireNewUpload);
        for (long db : new long[]{DATABASE - DB_FORECAST, DATABASE - DB_FORECAST + 1,
                DATABASE, DATABASE + 1}) {
            input.set(measured(TOTAL, TOTAL, db));
            assertEquals(StorageCapacityService.Level.BLOCKED, service.snapshot().level());
            assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                    service::requireNewUpload).code());
        }
    }

    @Test void failedOrImpossibleMeasurementsRefuseRatherThanBorrowingOtherDiskSpace() {
        var failed = new StorageCapacityService(() -> { throw new IOException("probe failed"); },
                RESERVE, BACKUP, DATABASE, DB_FORECAST);
        assertEquals("STORAGE_RESERVE", assertThrows(BusinessRuleException.class,
                failed::requireNewUpload).code());
        for (var invalid : new StorageCapacityService.Measurement[]{
                measured(-1, TOTAL, 0), measured(TOTAL, -1, 0),
                measured(TOTAL + 1, TOTAL, 0), measured(TOTAL, TOTAL + 1, 0),
                measured(TOTAL, TOTAL, -1)}) {
            var input = new AtomicReference<>(invalid);
            assertEquals(StorageCapacityService.Level.BLOCKED, capacity(input).snapshot().level());
        }
    }

    @Test void reserveArithmeticOverflowFailsClosed() {
        var service = new StorageCapacityService(() -> measured(TOTAL, TOTAL, 0),
                Long.MAX_VALUE, BACKUP, DATABASE, DB_FORECAST);
        assertEquals(StorageCapacityService.Level.BLOCKED, service.snapshot().level());
    }
}
