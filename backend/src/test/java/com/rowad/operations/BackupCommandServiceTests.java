package com.rowad.operations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class BackupCommandServiceTests {
    @TempDir Path root;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-27T12:00:00Z"),
            ZoneOffset.UTC);

    private BackupCommandService service() throws Exception {
        Path commands = Files.createDirectories(root.resolve("commands"));
        Path status = Files.createDirectories(root.resolve("status"));
        Files.writeString(status.resolve("rowad-backup-worker.properties"),
                "schemaVersion=1\ncheckedAtUtc=2026-09-27T11:59:00Z\n");
        return new BackupCommandService(commands.toString(),
                status.resolve("rowad-backup-command.properties").toString(), CLOCK);
    }

    @Test void queuesOneFiniteCommandAndRejectsOverlap() throws Exception {
        var commands = service();
        var queued = commands.request("BACKUP");
        assertEquals("QUEUED", queued.state());
        assertEquals("BACKUP", commands.read().action());
        assertTrue(Files.readString(root.resolve("commands/request.pending"))
                .contains("requestId=" + queued.requestId()));
        assertThrows(BusinessRuleException.class, () -> commands.request("RESTORE_VERIFY"));
        Files.move(root.resolve("commands/request.pending"),
                root.resolve("commands/request.processing"));
        assertEquals("RUNNING", commands.read().state());
        assertThrows(BusinessRuleException.class, () -> commands.request("BACKUP"));
        Files.delete(root.resolve("commands/request.processing"));
        Files.writeString(root.resolve("status/rowad-backup-command.properties"),
                "schemaVersion=1\nrequestId=" + queued.requestId()
                + "\naction=BACKUP\nstate=SUCCEEDED\natUtc=2026-09-27T12:01:00Z\n");
        assertEquals("SUCCEEDED", commands.read().state());
    }

    @Test void refusesStaleWorkerAndInvalidStatus() throws Exception {
        var commands = service();
        Files.writeString(root.resolve("status/rowad-backup-worker.properties"),
                "schemaVersion=1\ncheckedAtUtc=2026-09-27T11:40:00Z\n");
        assertEquals("UNAVAILABLE", commands.read().availability());
        assertThrows(BusinessRuleException.class, () -> commands.request("BACKUP"));
        Files.writeString(root.resolve("status/rowad-backup-worker.properties"),
                "schemaVersion=1\ncheckedAtUtc=2026-09-27T11:59:00Z\n");
        Files.writeString(root.resolve("status/rowad-backup-command.properties"),
                "schemaVersion=1\nrequestId=bad\naction=BACKUP\nstate=SUCCEEDED\natUtc=2026-09-27T12:00:00Z\n");
        assertEquals("UNAVAILABLE", commands.read().availability());
        Files.writeString(root.resolve("commands/request.pending"), "schemaVersion=1\naction=DELETE\n");
        assertEquals("UNAVAILABLE", commands.read().availability());
    }

    @Test void interruptedHostCommandNeedsOperatorReview() throws Exception {
        var commands = service();
        Files.writeString(root.resolve("commands/request.processing"),
                "schemaVersion=1\nrequestId=00000000-0000-0000-0000-000000000001"
                + "\naction=BACKUP\nrequestedAtUtc=2026-09-27T03:00:00Z\n");
        assertEquals("UNAVAILABLE", commands.read().availability());
        assertThrows(BusinessRuleException.class, () -> commands.request("BACKUP"));
    }

    @Test void failedHostResultAllowsASeparateRetryAndKeepsItsRequestIdentity() throws Exception {
        var commands = service();
        var first = commands.request("RESTORE_VERIFY");
        Files.move(root.resolve("commands/request.pending"),
                root.resolve("commands/request.processing"));
        Files.writeString(root.resolve("status/rowad-backup-command.properties"),
                "schemaVersion=1\nrequestId=" + first.requestId()
                        + "\naction=RESTORE_VERIFY\nstate=FAILED\natUtc=2026-09-27T12:01:00Z\n");
        Files.delete(root.resolve("commands/request.processing"));
        var failed = commands.read();
        assertEquals("FAILED", failed.state());
        assertEquals(first.requestId(), failed.requestId());
        assertEquals("RESTORE_VERIFY", failed.action());

        var retry = commands.request("RESTORE_VERIFY");
        assertNotEquals(first.requestId(), retry.requestId());
        assertEquals("QUEUED", commands.read().state());
        assertEquals(retry.requestId(), commands.read().requestId());
    }

    @Test void liveRestoreUsesTheSameExclusiveHostSlot() throws Exception {
        var commands = service();
        var queued = commands.request("RESTORE_LIVE");
        assertEquals("RESTORE_LIVE", commands.read().action());
        assertThrows(BusinessRuleException.class, () -> commands.request("BACKUP"));
        assertTrue(Files.readString(root.resolve("commands/request.pending"))
                .contains("action=RESTORE_LIVE"));
        assertEquals("QUEUED", queued.state());
    }
}
