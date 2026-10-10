package com.rowad.operations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

/** Fixed, non-secret status fields from a host-owned file; never a repository browser. */
@Component
public final class BackupStatusManifest {
    private static final long MAX_BYTES = 2048;
    private static final Duration OVERDUE = Duration.ofHours(26);
    private static final Duration TOLERATED_LOSS = Duration.ofHours(24);
    private static final Duration APPROACHING_LOSS = Duration.ofHours(22);
    private static final Set<String> FAILURE_CODES = Set.of("STATUS_UNAVAILABLE",
            "DOCKER_UNAVAILABLE", "BACKUP_FAILED", "NEW_POINT_NOT_VERIFIED", "RETENTION_FAILED");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final Duration RUNNING_STALE = Duration.ofHours(6);
    private static final Set<String> KEYS = Set.of("schemaVersion", "backupState",
            "lastAttemptAtUtc", "lastSuccessfulAtUtc", "restoreTestState",
            "lastRestoreTestAtUtc", "lastSuccessfulSnapshotId",
            "lastSuccessfulGenerationId", "lastSuccessfulCutoffUtc",
            "lastSuccessfulVerificationLevel", "lastRestoreTestDurationSeconds",
            "lastRestoreTestCutoffUtc", "lastRestoreTestOperator",
            "nextRestoreTestAtUtc", "nextRestoreTestOwner");
    private final Path path;
    private final Clock clock;

    public record Status(String backupState, Instant lastAttemptAtUtc,
            Instant lastSuccessfulAtUtc, Long lastSuccessAgeSeconds, boolean overdue,
            String restoreTestState,
            Instant lastRestoreTestAtUtc, Long lastRestoreTestDurationSeconds,
            Instant lastRestoreTestCutoffUtc, String lastRestoreTestOperator,
            Instant nextRestoreTestAtUtc, String nextRestoreTestOwner,
            Instant lastVerifiedCutoffUtc, String lastVerifiedSnapshotId,
            Long backupAgeSeconds, long toleratedDataLossSeconds,
            boolean approachingTolerance, boolean toleranceExceeded,
            String failureReasonCode, Instant failureAtUtc, boolean restoreVerificationOverdue) {}

    public BackupStatusManifest(@Value("${rowad.backup.status-manifest:}") String configured,
            Clock clock) {
        path = configured.isBlank() ? null : Path.of(configured).normalize();
        this.clock = clock;
    }

    public Status read() {
        if (path == null) return empty("NOT_CONFIGURED");
        try {
            if (!path.isAbsolute() || !path.getFileName().toString().equals("rowad-backup-status.properties")
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(path) > MAX_BYTES) return empty("UNAVAILABLE");
            byte[] data;
            try (var source = Files.newInputStream(path)) {
                data = source.readNBytes((int) MAX_BYTES + 1);
            }
            if (data.length > MAX_BYTES) return empty("UNAVAILABLE");
            Map<String, String> values = new HashMap<>();
            for (String line : new String(data, StandardCharsets.UTF_8).split("\\R", -1)) {
                if (line.isBlank()) continue;
                int equal = line.indexOf('=');
                if (equal <= 0 || equal == line.length() - 1
                        || !KEYS.contains(line.substring(0, equal))
                        || values.putIfAbsent(line.substring(0, equal),
                                line.substring(equal + 1)) != null) return empty("UNAVAILABLE");
            }
            if (!"1".equals(values.get("schemaVersion"))) return empty("UNAVAILABLE");
            String backup = values.get("backupState");
            String restore = values.get("restoreTestState");
            if (!Set.of("NEVER", "RUNNING", "FAILED", "SUCCEEDED").contains(backup)
                    || !Set.of("NOT_PERFORMED", "PASSED", "FAILED").contains(restore))
                return empty("UNAVAILABLE");
            Instant attempt = time(values.get("lastAttemptAtUtc"));
            Instant success = time(values.get("lastSuccessfulAtUtc"));
            Instant cutoff = time(values.get("lastSuccessfulCutoffUtc"));
            Instant restored = time(values.get("lastRestoreTestAtUtc"));
            Instant restoreCutoff = time(values.get("lastRestoreTestCutoffUtc"));
            Instant nextRestore = time(values.get("nextRestoreTestAtUtc"));
            Long restoreDuration = positiveSeconds(values.get("lastRestoreTestDurationSeconds"));
            Instant now = clock.instant();
            if ((!backup.equals("NEVER") && attempt == null)
                    || (backup.equals("SUCCEEDED") && success == null)
                    || (backup.equals("NEVER") && success != null)
                    || (!restore.equals("NOT_PERFORMED") && restored == null)
                    || (restore.equals("NOT_PERFORMED") && restored != null)
                    || future(attempt, now) || future(success, now) || future(cutoff, now)
                    || future(restored, now) || future(restoreCutoff, now))
                return empty("UNAVAILABLE");
            boolean hasDrillDetail = values.keySet().stream().anyMatch(key ->
                    key.equals("lastRestoreTestDurationSeconds")
                    || key.equals("lastRestoreTestCutoffUtc")
                    || key.equals("lastRestoreTestOperator")
                    || key.equals("nextRestoreTestAtUtc")
                    || key.equals("nextRestoreTestOwner"));
            if (hasDrillDetail && (!restore.equals("PASSED") || restored == null
                    || restoreDuration == null || restoreCutoff == null
                    || restoreCutoff.isAfter(restored) || nextRestore == null
                    || !nextRestore.isAfter(restored)
                    || nextRestore.isAfter(restored.plus(Duration.ofDays(35)))
                    || !operatorName(values.get("lastRestoreTestOperator"))
                    || !operatorName(values.get("nextRestoreTestOwner"))))
                return empty("UNAVAILABLE");
            boolean hasSnapshot = values.containsKey("lastSuccessfulSnapshotId")
                    || values.containsKey("lastSuccessfulGenerationId")
                    || values.containsKey("lastSuccessfulCutoffUtc")
                    || values.containsKey("lastSuccessfulVerificationLevel");
            if (hasSnapshot && (success == null || cutoff == null || cutoff.isAfter(success)
                    || !matches(values.get("lastSuccessfulSnapshotId"), "[a-f0-9]{64}")
                    || !matches(values.get("lastSuccessfulGenerationId"),
                            "dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}")
                    || !"SNAPSHOT_SANITY_CHECKED".equals(
                            values.get("lastSuccessfulVerificationLevel"))))
                return empty("UNAVAILABLE");
            if (backup.equals("SUCCEEDED") && success.isBefore(attempt))
                return empty("UNAVAILABLE");
            if (backup.equals("RUNNING")
                    && Duration.between(attempt, now).compareTo(RUNNING_STALE) > 0)
                backup = "STALE";
            Duration successAge = success == null ? null : Duration.between(success, now);
            Duration backupAge = hasSnapshot ? Duration.between(cutoff, now) : null;
            Failure failure = failure(backup, attempt, success, now);
            return new Status(backup, attempt, success,
                    successAge == null ? null : Math.max(0, successAge.getSeconds()),
                    backupAge != null && backupAge.compareTo(OVERDUE) > 0,
                    restore, restored, restoreDuration, restoreCutoff,
                    values.get("lastRestoreTestOperator"), nextRestore,
                    values.get("nextRestoreTestOwner"), hasSnapshot ? cutoff : null,
                    hasSnapshot ? values.get("lastSuccessfulSnapshotId") : null,
                    backupAge == null ? null : Math.max(0, backupAge.getSeconds()),
                    TOLERATED_LOSS.getSeconds(),
                    backupAge != null && backupAge.compareTo(APPROACHING_LOSS) >= 0
                            && backupAge.compareTo(TOLERATED_LOSS) <= 0,
                    backupAge != null && backupAge.compareTo(TOLERATED_LOSS) > 0,
                    failure.code(), failure.at(), nextRestore != null && now.isAfter(nextRestore));
        } catch (IOException | RuntimeException invalid) {
            // No file path, parser exception, or host command output crosses this boundary.
            return empty("UNAVAILABLE");
        }
    }

    private record Failure(String code, Instant at) {}

    private Failure failure(String backup, Instant attempt, Instant success, Instant now) {
        Failure fallback = new Failure(backup.equals("FAILED") ? "BACKUP_FAILED_DETAILS_UNAVAILABLE"
                : backup.equals("STALE") ? "BACKUP_RUNNING_STALE" : null,
                Set.of("FAILED", "STALE").contains(backup) ? attempt : null);
        Path scheduled = path.resolveSibling("scheduled-backup-last-run.json");
        if (!Files.exists(scheduled, LinkOption.NOFOLLOW_LINKS)) return fallback;
        try {
            if (!Files.isRegularFile(scheduled, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(scheduled) > MAX_BYTES) return new Failure("STATUS_UNAVAILABLE", null);
            byte[] bytes;
            try (var input = Files.newInputStream(scheduled)) { bytes = input.readNBytes((int) MAX_BYTES + 1); }
            if (bytes.length > MAX_BYTES) return new Failure("STATUS_UNAVAILABLE", null);
            var value = JSON.readTree(bytes);
            Set<String> fields = Set.of("schemaVersion", "operation", "runId", "state", "step",
                    "exitCode", "startedAtUtc", "updatedAtUtc", "failureCode");
            if (!value.isObject() || !fields.containsAll(value.propertyNames())
                    || value.path("schemaVersion").asInt(-1) != 1
                    || !value.path("operation").asText().equals("scheduled-backup")
                    || !value.path("runId").asText().matches("[a-f0-9]{32}")
                    || !Set.of("RUNNING", "FAILED", "SUCCEEDED").contains(value.path("state").asText())
                    || !value.path("step").asText().matches("[A-Za-z0-9_.-]{1,64}"))
                return new Failure("STATUS_UNAVAILABLE", null);
            Instant started = Instant.parse(value.path("startedAtUtc").asText());
            Instant updated = Instant.parse(value.path("updatedAtUtc").asText());
            if (started.isAfter(updated) || future(updated, now)) return new Failure("STATUS_UNAVAILABLE", null);
            if (!value.path("state").asText().equals("FAILED")) return fallback;
            String code = value.path("failureCode").asText();
            if (!FAILURE_CODES.contains(code) || value.path("exitCode").asInt(0) == 0)
                return new Failure("STATUS_UNAVAILABLE", updated);
            if ((success != null && !updated.isAfter(success))
                    || (attempt != null && updated.isBefore(attempt))) return fallback;
            return new Failure(code, updated);
        } catch (Exception invalid) {
            return new Failure("STATUS_UNAVAILABLE", null);
        }
    }

    private static boolean future(Instant value, Instant now) {
        return value != null && value.isAfter(now.plus(Duration.ofMinutes(2)));
    }

    private static boolean matches(String value, String pattern) {
        return value != null && value.matches(pattern);
    }

    private static Instant time(String raw) {
        return raw == null ? null : Instant.parse(raw);
    }

    private static Long positiveSeconds(String raw) {
        if (raw == null) return null;
        long seconds = Long.parseLong(raw);
        return seconds > 0 && seconds <= 604800 ? seconds : null;
    }

    private static boolean operatorName(String raw) {
        return raw != null && raw.matches("[\\p{L}0-9 ._@-]{3,100}");
    }

    private Status empty(String state) {
        Failure failure = path != null && path.isAbsolute()
                && path.getFileName().toString().equals("rowad-backup-status.properties")
                ? failure(state, null, null, clock.instant()) : new Failure(null, null);
        return new Status(state, null, null, null, false, "NOT_PERFORMED", null,
                null, null, null, null, null, null, null, null,
                TOLERATED_LOSS.getSeconds(), false, false,
                failure.code() == null ? "STATUS_UNAVAILABLE" : failure.code(), failure.at(), false);
    }
}
