package com.rowad.operations;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads only a bounded host measurement of the approved backup repository partition. */
@Component
public final class BackupDiskStatusReader {
    private static final int MAX_BYTES = 512;
    private static final Duration MAX_AGE = Duration.ofHours(1);
    private static final Set<String> KEYS = Set.of("schemaVersion", "measuredAtUtc",
            "partition", "totalBytes", "freeBytes", "availableForBackupBytes");
    private final Path path;
    private final Clock clock;

    public record Status(String availability, String partition, Instant measuredAtUtc,
            long totalBytes, long freeBytes, long availableForBackupBytes) {}

    public BackupDiskStatusReader(
            @Value("${rowad.backup.disk-status-manifest:}") String configured, Clock clock) {
        this.path = configured == null || configured.isBlank() ? null : Path.of(configured).normalize();
        this.clock = clock;
    }

    public Status read() {
        if (path == null) return unavailable("NOT_CONFIGURED");
        try {
            if (!path.isAbsolute()
                    || !path.getFileName().toString().equals("rowad-backup-disk.properties")
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(path) > MAX_BYTES) return unavailable("UNAVAILABLE");
            byte[] bytes;
            try (var input = Files.newInputStream(path)) { bytes = input.readNBytes(MAX_BYTES + 1); }
            if (bytes.length > MAX_BYTES) return unavailable("UNAVAILABLE");
            Map<String, String> fields = new HashMap<>();
            for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\R", -1)) {
                if (line.isBlank()) continue;
                int equal = line.indexOf('=');
                if (equal <= 0 || equal == line.length() - 1
                        || !KEYS.contains(line.substring(0, equal))
                        || fields.putIfAbsent(line.substring(0, equal), line.substring(equal + 1)) != null) {
                    return unavailable("UNAVAILABLE");
                }
            }
            if (fields.size() != KEYS.size() || !"1".equals(fields.get("schemaVersion"))
                    || !fields.get("partition").matches("[A-Z]:")) return unavailable("UNAVAILABLE");
            Instant measured = Instant.parse(fields.get("measuredAtUtc"));
            long total = Long.parseLong(fields.get("totalBytes"));
            long free = Long.parseLong(fields.get("freeBytes"));
            long available = Long.parseLong(fields.get("availableForBackupBytes"));
            Instant now = clock.instant();
            if (total <= 0 || free < 0 || free > total || available < 0 || available > free
                    || measured.isAfter(now.plus(Duration.ofMinutes(2)))) {
                return unavailable("UNAVAILABLE");
            }
            String availability = Duration.between(measured, now).compareTo(MAX_AGE) > 0
                    ? "STALE" : "CURRENT";
            return new Status(availability, fields.get("partition"), measured,
                    total, free, available);
        } catch (Exception invalid) {
            return unavailable("UNAVAILABLE");
        }
    }

    private static Status unavailable(String availability) {
        return new Status(availability, null, null, 0, 0, 0);
    }
}
