package com.rowad.operations;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Expiry of inspected local public certificates, never a claim about the served endpoint/trust. */
@Component
public final class CertificateStatusReader {
    private static final int MAX_BYTES = 768;
    private static final Set<String> BASE = Set.of("schemaVersion", "measuredAtUtc", "state");
    private static final Set<String> DATES = Set.of("serverNotBeforeUtc", "serverNotAfterUtc",
            "caNotBeforeUtc", "caNotAfterUtc");
    private final Path path;
    private final Clock clock;

    public record Status(String availability, String state, Instant measuredAtUtc,
            Instant serverNotAfterUtc, Instant caNotAfterUtc, String scope,
            boolean servedCertificateVerified, boolean clientTrustVerified) {}

    public CertificateStatusReader(@Value("${rowad.backup.status-manifest:}") String backupManifest,
            Clock clock) {
        this.clock = clock;
        Path backup = backupManifest == null || backupManifest.isBlank() ? null : Path.of(backupManifest);
        this.path = backup == null || backup.getParent() == null ? null
                : backup.getParent().resolve("rowad-certificate-status.properties");
    }

    public Status read() {
        if (path == null) return unknown("NOT_CONFIGURED");
        try {
            if (!path.isAbsolute() || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(path) > MAX_BYTES) return unknown("UNAVAILABLE");
            byte[] bytes;
            try (var source = Files.newInputStream(path)) { bytes = source.readNBytes(MAX_BYTES + 1); }
            if (bytes.length > MAX_BYTES) return unknown("UNAVAILABLE");
            var fields = new HashMap<String, String>();
            for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\R", -1)) {
                if (line.isBlank()) continue;
                int split = line.indexOf('=');
                if (split < 1 || split == line.length() - 1) return unknown("UNAVAILABLE");
                String key = line.substring(0, split);
                if ((!BASE.contains(key) && !DATES.contains(key))
                        || fields.putIfAbsent(key, line.substring(split + 1)) != null)
                    return unknown("UNAVAILABLE");
            }
            if (!fields.keySet().containsAll(BASE) || !"1".equals(fields.get("schemaVersion")))
                return unknown("UNAVAILABLE");
            Instant measured = Instant.parse(fields.get("measuredAtUtc"));
            Instant now = clock.instant();
            if (measured.isAfter(now.plusSeconds(120))) return unknown("UNAVAILABLE");
            String availability = Duration.between(measured, now).compareTo(Duration.ofHours(1)) > 0
                    ? "STALE" : "CURRENT";
            String state = fields.get("state");
            if (Set.of("MISSING", "INVALID", "UNAVAILABLE").contains(state)) {
                if (fields.size() != BASE.size()) return unknown("UNAVAILABLE");
                return status(availability, state, measured, null, null);
            }
            if (!"INSPECTED".equals(state) || !fields.keySet().containsAll(DATES)
                    || fields.size() != BASE.size() + DATES.size()) return unknown("UNAVAILABLE");
            Instant leafStart = Instant.parse(fields.get("serverNotBeforeUtc"));
            Instant leafEnd = Instant.parse(fields.get("serverNotAfterUtc"));
            Instant caStart = Instant.parse(fields.get("caNotBeforeUtc"));
            Instant caEnd = Instant.parse(fields.get("caNotAfterUtc"));
            if (!leafEnd.isAfter(leafStart) || !caEnd.isAfter(caStart) || leafEnd.isAfter(caEnd))
                return unknown("UNAVAILABLE");
            String expiry = now.isBefore(leafStart) || now.isBefore(caStart) ? "NOT_YET_VALID"
                    : !now.isBefore(leafEnd) || !now.isBefore(caEnd) ? "EXPIRED"
                    : !leafEnd.isAfter(now.plus(Duration.ofDays(30))) ? "RENEWAL_DUE"
                    : !caEnd.isAfter(now.plus(Duration.ofDays(90))) ? "CA_ROLLOVER_DUE" : "OK";
            return status(availability, expiry, measured, leafEnd, caEnd);
        } catch (Exception unavailable) { return unknown("UNAVAILABLE"); }
    }

    private Status unknown(String availability) { return status(availability, "UNKNOWN", null, null, null); }
    private Status status(String availability, String state, Instant at, Instant leafEnd, Instant caEnd) {
        return new Status(availability, state, at, leafEnd, caEnd,
                "LOCAL_CERTIFICATE_FILES_ONLY", false, false);
    }
}
