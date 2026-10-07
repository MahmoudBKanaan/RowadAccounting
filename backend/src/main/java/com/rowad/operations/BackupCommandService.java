package com.rowad.operations;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** One bounded command slot shared with the approved Windows host worker. */
@Service
public final class BackupCommandService {
    private static final Set<String> KEYS = Set.of("schemaVersion", "requestId", "action",
            "state", "atUtc");
    private final Path root;
    private final Path result;
    private final Clock clock;

    public record Status(String availability, String requestId, String action, String state,
            Instant atUtc) {}

    public BackupCommandService(@Value("${rowad.backup.command-root:}") String configuredRoot,
            @Value("${rowad.backup.command-status-manifest:}") String configuredResult,
            Clock clock) {
        root = configuredRoot == null || configuredRoot.isBlank() ? null
                : Path.of(configuredRoot).normalize();
        result = configuredResult == null || configuredResult.isBlank() ? null
                : Path.of(configuredResult).normalize();
        this.clock = clock;
    }

    public synchronized Status request(String action) {
        if (!Set.of("BACKUP", "RESTORE_VERIFY", "RESTORE_LIVE").contains(action)) {
            throw BusinessRuleException.invalidInput("INVALID_BACKUP_ACTION", "عملية النسخ غير صالحة.");
        }
        if (!ready()) throw BusinessRuleException.unavailable("BACKUP_HOST_UNAVAILABLE",
                "لم يُضبط عامل النسخ الاحتياطي على المضيف.");
        if (Files.exists(root.resolve("request.pending"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(root.resolve("request.processing"), LinkOption.NOFOLLOW_LINKS)) {
            throw BusinessRuleException.conflict("BACKUP_COMMAND_ACTIVE",
                    "توجد عملية نسخ أو تحقق من الاستعادة قيد التنفيذ.");
        }
        String id = UUID.randomUUID().toString();
        Instant now = clock.instant();
        byte[] payload = ("schemaVersion=1\nrequestId=" + id + "\naction=" + action
                + "\nrequestedAtUtc=" + now + "\n").getBytes(StandardCharsets.UTF_8);
        Path temporary = root.resolve("request." + id + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(payload);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temporary, root.resolve("request.pending"), StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.FileAlreadyExistsException busy) {
            throw BusinessRuleException.conflict("BACKUP_COMMAND_ACTIVE",
                    "توجد عملية نسخ أو تحقق من الاستعادة قيد التنفيذ.");
        } catch (Exception unavailable) {
            throw BusinessRuleException.unavailable("BACKUP_HOST_UNAVAILABLE",
                    "تعذر إرسال العملية إلى مضيف النسخ الاحتياطي.");
        } finally {
            try { Files.deleteIfExists(temporary); } catch (Exception ignored) { /* host ignores .tmp */ }
        }
        return new Status("CURRENT", id, action, "QUEUED", now);
    }

    public Status read() {
        if (root == null || result == null)
            return new Status("NOT_CONFIGURED", null, null, "UNAVAILABLE", null);
        if (!ready()) return new Status("UNAVAILABLE", null, null, "UNAVAILABLE", null);
        try {
            for (String file : new String[] {"request.processing", "request.pending"}) {
                Path path = root.resolve(file);
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    Map<String, String> fields = parse(path, Set.of("schemaVersion", "requestId",
                            "action", "requestedAtUtc"));
                    if (fields == null || !"1".equals(fields.get("schemaVersion")))
                        return new Status("UNAVAILABLE", null, null, "UNAVAILABLE", null);
                    UUID.fromString(fields.get("requestId"));
                    if (!Set.of("BACKUP", "RESTORE_VERIFY", "RESTORE_LIVE").contains(fields.get("action")))
                        return new Status("UNAVAILABLE", null, null, "UNAVAILABLE", null);
                    Instant requested = Instant.parse(fields.get("requestedAtUtc"));
                    if (file.endsWith("processing")
                            && requested.isBefore(clock.instant().minus(Duration.ofHours(8)))) {
                        return new Status("UNAVAILABLE", fields.get("requestId"),
                                fields.get("action"), "UNAVAILABLE", requested);
                    }
                    return new Status("CURRENT", fields.get("requestId"), fields.get("action"),
                            file.endsWith("processing") ? "RUNNING" : "QUEUED", requested);
                }
            }
            if (!Files.exists(result, LinkOption.NOFOLLOW_LINKS))
                return new Status("CURRENT", null, null, "IDLE", null);
            Map<String, String> fields = parse(result, KEYS);
            if (fields == null || !"1".equals(fields.get("schemaVersion")))
                return new Status("UNAVAILABLE", null, null, "UNAVAILABLE", null);
            UUID.fromString(fields.get("requestId"));
            if (!Set.of("BACKUP", "RESTORE_VERIFY", "RESTORE_LIVE").contains(fields.get("action"))
                    || !Set.of("SUCCEEDED", "FAILED").contains(fields.get("state"))) {
                return new Status("UNAVAILABLE", null, null, "UNAVAILABLE", null);
            }
            return new Status("CURRENT", fields.get("requestId"), fields.get("action"),
                    fields.get("state"), Instant.parse(fields.get("atUtc")));
        } catch (Exception invalid) {
            return new Status("UNAVAILABLE", null, null, "UNAVAILABLE", null);
        }
    }

    private boolean ready() {
        if (root == null || result == null || !root.isAbsolute() || !result.isAbsolute()
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !result.getFileName().toString().equals("rowad-backup-command.properties"))
            return false;
        if (Files.isRegularFile(root.resolve("request.processing"), LinkOption.NOFOLLOW_LINKS))
            return true;
        try {
            Map<String, String> heartbeat = parse(result.resolveSibling("rowad-backup-worker.properties"),
                    Set.of("schemaVersion", "checkedAtUtc"));
            if (heartbeat == null || !"1".equals(heartbeat.get("schemaVersion"))) return false;
            Instant at = Instant.parse(heartbeat.get("checkedAtUtc"));
            Instant now = clock.instant();
            return !at.isAfter(now.plus(Duration.ofMinutes(2)))
                    && !at.isBefore(now.minus(Duration.ofMinutes(5)));
        } catch (Exception invalid) { return false; }
    }

    private static Map<String, String> parse(Path path, Set<String> keys) throws Exception {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 512)
            return null;
        byte[] bytes;
        try (var stream = Files.newInputStream(path)) { bytes = stream.readNBytes(513); }
        if (bytes.length > 512) return null;
        Map<String, String> fields = new HashMap<>();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\R")) {
            int equals = line.indexOf('=');
            if (equals < 1 || equals == line.length() - 1 || !keys.contains(line.substring(0, equals))
                    || fields.putIfAbsent(line.substring(0, equals), line.substring(equals + 1)) != null)
                return null;
        }
        return fields.size() == keys.size() ? fields : null;
    }
}
