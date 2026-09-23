package com.rowad.operations;

import java.io.IOException;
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

/** Bounded, read-only host measurements; no commands, paths or secrets leave this boundary. */
@Component
public final class HostStatusReader {
    private static final int MAX_BYTES = 512;
    private static final Duration MAX_AGE = Duration.ofHours(26);
    private static final Set<String> KEYS = Set.of("schemaVersion", "checkedAtUtc",
            "diskTotalBytes", "diskUsableBytes", "clockState");
    private final Path path;
    private final Clock clock;

    public record Status(String availability, String clockState, Instant checkedAtUtc,
            long diskTotalBytes, long diskUsableBytes) {
        public boolean current() { return "CURRENT".equals(availability); }
    }

    public HostStatusReader(@Value("${rowad.host.status-manifest:}") String configured,
            Clock clock) {
        this.path = configured == null || configured.isBlank()
                ? null : Path.of(configured).normalize();
        this.clock = clock;
    }

    public boolean configured() { return path != null; }

    public Status read() {
        if (path == null) return unavailable("NOT_CONFIGURED");
        try {
            if (!path.isAbsolute()
                    || !path.getFileName().toString().equals("rowad-host-status.properties")
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(path) > MAX_BYTES) return unavailable("UNAVAILABLE");
            byte[] data;
            try (var source = Files.newInputStream(path)) {
                data = source.readNBytes(MAX_BYTES + 1);
            }
            if (data.length > MAX_BYTES) return unavailable("UNAVAILABLE");
            Map<String, String> values = new HashMap<>();
            for (String line : new String(data, StandardCharsets.UTF_8).split("\\R", -1)) {
                if (line.isBlank()) continue;
                int equal = line.indexOf('=');
                if (equal <= 0 || equal == line.length() - 1
                        || !KEYS.contains(line.substring(0, equal))
                        || values.putIfAbsent(line.substring(0, equal),
                                line.substring(equal + 1)) != null) return unavailable("UNAVAILABLE");
            }
            if (!"1".equals(values.get("schemaVersion"))
                    || !Set.of("NOT_CHECKED", "PASSED", "DRIFT", "BACKWARDS")
                            .contains(values.get("clockState"))) return unavailable("UNAVAILABLE");
            Instant checked = Instant.parse(values.get("checkedAtUtc"));
            long total = Long.parseLong(values.get("diskTotalBytes"));
            long usable = Long.parseLong(values.get("diskUsableBytes"));
            Instant now = clock.instant();
            if (total <= 0 || usable < 0 || usable > total
                    || checked.isAfter(now.plus(Duration.ofMinutes(2))))
                return unavailable("UNAVAILABLE");
            String availability = Duration.between(checked, now).compareTo(MAX_AGE) > 0
                    ? "STALE" : "CURRENT";
            return new Status(availability, values.get("clockState"), checked, total, usable);
        } catch (IOException | RuntimeException invalid) {
            return unavailable("UNAVAILABLE");
        }
    }

    private static Status unavailable(String availability) {
        return new Status(availability, "NOT_CHECKED", null, 0, 0);
    }
}
