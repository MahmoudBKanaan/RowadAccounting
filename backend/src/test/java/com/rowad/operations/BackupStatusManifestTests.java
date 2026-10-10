package com.rowad.operations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class BackupStatusManifestTests {
    private static final Clock NOW = Clock.fixed(Instant.parse("2026-09-23T12:00:00Z"),
            ZoneOffset.UTC);
    @TempDir Path temporary;

    private BackupStatusManifest reader() {
        return new BackupStatusManifest(temporary.resolve("rowad-backup-status.properties")
                .toString(), NOW);
    }

    private void write(String content) throws Exception {
        Files.writeString(temporary.resolve("rowad-backup-status.properties"), content);
    }

    @Test void noFileOrExplicitNeverDoesNotInventSuccess() throws Exception {
        assertEquals("NOT_CONFIGURED", new BackupStatusManifest("", NOW).read().backupState());
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write("schemaVersion=1\nbackupState=NEVER\nrestoreTestState=NOT_PERFORMED\n");
        var state = reader().read();
        assertEquals("NEVER", state.backupState());
        assertNull(state.lastSuccessfulAtUtc());
        assertNull(state.lastSuccessAgeSeconds());
        assertFalse(state.overdue());
        assertEquals("NOT_PERFORMED", state.restoreTestState());
    }

    @Test void keepsActualSuccessAcrossRunningAndFailedAttemptsAndWarnsAfter26Hours()
            throws Exception {
        String success = "lastSuccessfulAtUtc=2026-09-22T09:00:00Z\n"
                + identity("2026-09-22T09:00:00Z");
        write("schemaVersion=1\nbackupState=RUNNING\nlastAttemptAtUtc=2026-09-23T10:00:00Z\n"
                + success + "restoreTestState=NOT_PERFORMED\n");
        assertEquals("RUNNING", reader().read().backupState());
        assertTrue(reader().read().overdue());
        write("schemaVersion=1\nbackupState=RUNNING\nlastAttemptAtUtc=2026-09-23T04:00:00Z\n"
                + success + "restoreTestState=NOT_PERFORMED\n");
        assertEquals("STALE", reader().read().backupState());
        write("schemaVersion=1\nbackupState=FAILED\nlastAttemptAtUtc=2026-09-23T11:00:00Z\n"
                + success + "restoreTestState=FAILED\n"
                + "lastRestoreTestAtUtc=2026-09-21T08:00:00Z\n");
        var failed = reader().read();
        assertEquals("FAILED", failed.backupState());
        assertEquals(Instant.parse("2026-09-22T09:00:00Z"), failed.lastSuccessfulAtUtc());
        assertEquals(27 * 3600L, failed.lastSuccessAgeSeconds());
        assertEquals("FAILED", failed.restoreTestState());
        assertTrue(failed.overdue());
        write("schemaVersion=1\nbackupState=SUCCEEDED\nlastAttemptAtUtc=2026-09-23T09:00:00Z\n"
                + "lastSuccessfulAtUtc=2026-09-23T09:00:00Z\n"
                + "restoreTestState=PASSED\nlastRestoreTestAtUtc=2026-09-22T12:00:00Z\n");
        assertFalse(reader().read().overdue());
        assertEquals(3 * 3600L, reader().read().lastSuccessAgeSeconds());
        assertEquals("PASSED", reader().read().restoreTestState());
    }

    @Test void rejectsUnboundedOrSecretBearingInputWithoutReturningIt() throws Exception {
        write("schemaVersion=1\nbackupState=SUCCEEDED\nrestoreTestState=NOT_PERFORMED\n");
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write("schemaVersion=1\nbackupState=SUCCEEDED\n"
                + "lastAttemptAtUtc=2026-09-23T10:00:00Z\n"
                + "lastSuccessfulAtUtc=2026-09-22T10:00:00Z\n"
                + "restoreTestState=NOT_PERFORMED\n");
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write("schemaVersion=1\nbackupState=NEVER\nrestoreTestState=NOT_PERFORMED\n"
                + "repositoryPassword=secret\n");
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write("schemaVersion=1\nbackupState=NEVER\nbackupState=SUCCEEDED\n"
                + "restoreTestState=NOT_PERFORMED\n");
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write("x".repeat(2049));
        assertEquals("UNAVAILABLE", reader().read().backupState());
    }

    @Test void acceptsSanityCheckedSnapshotWithoutClaimingRestoreAndRejectsIncompleteIdentity()
            throws Exception {
        String base = "schemaVersion=1\nbackupState=SUCCEEDED\n"
                + "lastAttemptAtUtc=2026-09-23T10:00:00Z\n"
                + "lastSuccessfulAtUtc=2026-09-23T10:03:00Z\n"
                + "restoreTestState=NOT_PERFORMED\n";
        String snapshot = "lastSuccessfulSnapshotId=" + "a".repeat(64) + "\n"
                + "lastSuccessfulGenerationId=dump-20260923T100000Z-1234abcd\n"
                + "lastSuccessfulCutoffUtc=2026-09-23T10:01:00Z\n"
                + "lastSuccessfulVerificationLevel=SNAPSHOT_SANITY_CHECKED\n";
        write(base + snapshot);
        assertEquals("SUCCEEDED", reader().read().backupState());
        assertEquals("NOT_PERFORMED", reader().read().restoreTestState());
        write(base + snapshot.replace("lastSuccessfulVerificationLevel=SNAPSHOT_SANITY_CHECKED\n", ""));
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write(base + snapshot.replace("10:01:00Z", "10:04:00Z"));
        assertEquals("UNAVAILABLE", reader().read().backupState());
    }

    @Test void warningStartsAfterTwentySixHoursFromCutoffNotFromFailedAttempt()
            throws Exception {
        String base = "schemaVersion=1\nbackupState=FAILED\n"
                + "lastAttemptAtUtc=2026-09-23T11:59:00Z\n"
                + "restoreTestState=NOT_PERFORMED\n";
        write(base + "lastSuccessfulAtUtc=2026-09-22T10:00:00Z\n" + identity("2026-09-22T10:00:00Z"));
        assertEquals(26 * 3600L, reader().read().lastSuccessAgeSeconds());
        assertFalse(reader().read().overdue());
        write(base + "lastSuccessfulAtUtc=2026-09-22T09:59:59Z\n" + identity("2026-09-22T09:59:59Z"));
        assertEquals(26 * 3600L + 1, reader().read().lastSuccessAgeSeconds());
        assertTrue(reader().read().overdue());
    }

    private static String identity(String cutoff) {
        return "lastSuccessfulSnapshotId=" + "a".repeat(64) + "\n"
                + "lastSuccessfulGenerationId=dump-20260922T090000Z-1234abcd\n"
                + "lastSuccessfulCutoffUtc=" + cutoff + "\n"
                + "lastSuccessfulVerificationLevel=SNAPSHOT_SANITY_CHECKED\n";
    }

    private void point(String cutoff) throws Exception {
        write("schemaVersion=1\nbackupState=SUCCEEDED\nlastAttemptAtUtc=2026-09-23T10:00:00Z\n"
                + "lastSuccessfulAtUtc=2026-09-23T11:00:00Z\nrestoreTestState=NOT_PERFORMED\n"
                + identity(cutoff));
    }

    private void scheduled(String code, String updated) throws Exception {
        Files.writeString(temporary.resolve("scheduled-backup-last-run.json"), """
            {"schemaVersion":1,"operation":"scheduled-backup","runId":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            "state":"FAILED","step":"scheduled-backup-failed","exitCode":1,
            "startedAtUtc":"2026-09-23T11:00:00Z","updatedAtUtc":"%s","failureCode":"%s"}
            """.formatted(updated, code));
    }

    @Test void exposureUsesVerifiedCutoffInsteadOfLaterCompletion() throws Exception {
        point("2026-09-22T09:00:00Z");
        var status = reader().read();
        assertEquals(Instant.parse("2026-09-22T09:00:00Z"), status.lastVerifiedCutoffUtc());
        assertEquals("a".repeat(64), status.lastVerifiedSnapshotId());
        assertEquals(3600L, status.lastSuccessAgeSeconds());
        assertEquals(27 * 3600L, status.backupAgeSeconds());
        assertEquals(86400L, status.toleratedDataLossSeconds());
        assertTrue(status.toleranceExceeded());
        assertTrue(status.overdue());
    }

    @Test void toleranceAndApproachingBoundariesUseUnroundedAge() throws Exception {
        point("2026-09-22T14:00:01Z");
        assertFalse(reader().read().approachingTolerance());
        point("2026-09-22T14:00:00Z");
        assertTrue(reader().read().approachingTolerance());
        point("2026-09-22T12:00:00Z");
        assertTrue(reader().read().approachingTolerance());
        assertFalse(reader().read().toleranceExceeded());
        point("2026-09-22T11:59:59Z");
        assertFalse(reader().read().approachingTolerance());
        assertTrue(reader().read().toleranceExceeded());
        assertFalse(reader().read().overdue());
    }

    @Test void legacyCompletionDoesNotInventVerifiedPointOrExposureAge() throws Exception {
        point("2026-09-23T10:00:00Z");
        write(Files.readString(temporary.resolve("rowad-backup-status.properties"))
                .lines().filter(line -> !line.startsWith("lastSuccessfulSnapshot")
                        && !line.startsWith("lastSuccessfulGeneration")
                        && !line.startsWith("lastSuccessfulCutoff")
                        && !line.startsWith("lastSuccessfulVerification"))
                .collect(java.util.stream.Collectors.joining("\n")));
        var status = reader().read();
        assertNull(status.backupAgeSeconds());
        assertNull(status.lastVerifiedSnapshotId());
        assertNull(status.lastVerifiedCutoffUtc());
        assertFalse(status.overdue());
    }

    @Test void exposesOnlyAllowlistedScheduledFailureAndPreservesVerifiedPoint() throws Exception {
        point("2026-09-23T10:00:00Z");
        scheduled("DOCKER_UNAVAILABLE", "2026-09-23T11:59:00Z");
        assertEquals("DOCKER_UNAVAILABLE", reader().read().failureReasonCode());
        assertEquals("a".repeat(64), reader().read().lastVerifiedSnapshotId());
        assertEquals(Instant.parse("2026-09-23T11:59:00Z"), reader().read().failureAtUtc());
        scheduled("RETENTION_FAILED", "2026-09-23T11:59:00Z");
        assertEquals("RETENTION_FAILED", reader().read().failureReasonCode());
    }

    @Test void oldScheduledFailureDoesNotOverrideNewSuccessfulBackup() throws Exception {
        point("2026-09-23T10:00:00Z");
        scheduled("DOCKER_UNAVAILABLE", "2026-09-23T11:00:00Z");
        assertNull(reader().read().failureReasonCode());
    }

    @Test void firstScheduledFailureIsVisibleWithoutInventingAnInitialSnapshot() throws Exception {
        scheduled("DOCKER_UNAVAILABLE", "2026-09-23T11:59:00Z");
        var status = reader().read();
        assertEquals("UNAVAILABLE", status.backupState());
        assertEquals("DOCKER_UNAVAILABLE", status.failureReasonCode());
        assertEquals(Instant.parse("2026-09-23T11:59:00Z"), status.failureAtUtc());
        assertNull(status.lastVerifiedCutoffUtc());
        assertNull(status.lastVerifiedSnapshotId());
        assertNull(status.backupAgeSeconds());
        write("invalid status");
        assertEquals("DOCKER_UNAVAILABLE", reader().read().failureReasonCode());
        assertNull(reader().read().lastVerifiedSnapshotId());
        assertEquals("STATUS_UNAVAILABLE", new BackupStatusManifest("", NOW).read().failureReasonCode());
    }

    @Test void unsafeScheduledStatusReturnsUnknownWithoutLeakingContent() throws Exception {
        point("2026-09-23T10:00:00Z");
        scheduled("C:/private/password=synthetic-secret", "2026-09-23T11:59:00Z");
        assertEquals("STATUS_UNAVAILABLE", reader().read().failureReasonCode());
        assertFalse(reader().read().toString().contains("synthetic-secret"));
        scheduled("DOCKER_UNAVAILABLE", "2026-09-24T11:59:00Z");
        assertEquals("STATUS_UNAVAILABLE", reader().read().failureReasonCode());
        Files.writeString(temporary.resolve("scheduled-backup-last-run.json"), "x".repeat(2049));
        assertEquals("STATUS_UNAVAILABLE", reader().read().failureReasonCode());
        scheduled("DOCKER_UNAVAILABLE", "2026-09-23T11:59:00Z");
        var file = temporary.resolve("scheduled-backup-last-run.json");
        Files.writeString(file, Files.readString(file).replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"));
        assertEquals("STATUS_UNAVAILABLE", reader().read().failureReasonCode());
    }

    @Test void failedBackupWithoutDetailedRecordExplicitlyReportsUnknownDetail() throws Exception {
        point("2026-09-23T10:00:00Z");
        var file = temporary.resolve("rowad-backup-status.properties");
        Files.writeString(file, Files.readString(file).replace("backupState=SUCCEEDED", "backupState=FAILED"));
        assertEquals("BACKUP_FAILED_DETAILS_UNAVAILABLE", reader().read().failureReasonCode());
        assertEquals("a".repeat(64), reader().read().lastVerifiedSnapshotId());
    }

    @Test void publishesMeasuredRestoreAndRejectsIncompleteOrOutOfWindowDrill() throws Exception {
        String base = "schemaVersion=1\nbackupState=SUCCEEDED\n"
                + "lastAttemptAtUtc=2026-09-23T09:00:00Z\n"
                + "lastSuccessfulAtUtc=2026-09-23T09:05:00Z\n"
                + "restoreTestState=PASSED\nlastRestoreTestAtUtc=2026-09-23T11:00:00Z\n";
        String detail = "lastRestoreTestDurationSeconds=1800\n"
                + "lastRestoreTestCutoffUtc=2026-09-23T09:00:00Z\n"
                + "lastRestoreTestOperator=Host Operator\n"
                + "nextRestoreTestAtUtc=2026-10-23T09:00:00Z\n"
                + "nextRestoreTestOwner=Host Operator\n";
        write(base + detail);
        var status = reader().read();
        assertEquals(1800L, status.lastRestoreTestDurationSeconds());
        assertEquals("Host Operator", status.nextRestoreTestOwner());
        write(base + detail.replace("Host Operator", "systemadmin@rowad.com"));
        var assigned = reader().read();
        assertEquals("PASSED", assigned.restoreTestState());
        assertEquals("systemadmin@rowad.com", assigned.lastRestoreTestOperator());
        assertEquals("systemadmin@rowad.com", assigned.nextRestoreTestOwner());
        write(base + detail.replace("Host Operator", "systemadmin@rowad.com;command"));
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write(base + detail.replace("nextRestoreTestOwner=Host Operator\n", ""));
        assertEquals("UNAVAILABLE", reader().read().backupState());
        write(base + detail.replace("2026-10-23T09:00:00Z", "2026-11-23T09:00:00Z"));
        assertEquals("UNAVAILABLE", reader().read().backupState());
    }
}
