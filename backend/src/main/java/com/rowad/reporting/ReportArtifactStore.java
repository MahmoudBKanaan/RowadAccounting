package com.rowad.reporting;

import com.rowad.operations.BusinessRuleException;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Protected, flat export directory. Only UUID-named artifacts belong to this store. */
@Component
public class ReportArtifactStore {
    private static final Pattern ARTIFACT = Pattern.compile(
            "rowad-report-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.(pdf|zip)");
    private static final Pattern PARTIAL = Pattern.compile(
            "rowad-report-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-[-0-9]+\\.partial");
    private final Path root;

    public ReportArtifactStore(@Value("${ROWAD_REPORT_TEMP_ROOT:}") String configuredRoot) {
        if (configuredRoot == null || configuredRoot.isBlank()) { root = null; return; }
        Path configured = Path.of(configuredRoot);
        if (!configured.isAbsolute()) throw new IllegalArgumentException(
                "Report temp root must be an absolute protected path");
        root = configured.normalize();
    }

    public boolean isConfigured() { return root != null; }

    private Path directory() {
        if (root == null) throw BusinessRuleException.unavailable("REPORT_STORAGE_UNAVAILABLE",
                "مساحة حفظ التقارير غير متاحة حالياً.");
        try {
            Files.createDirectories(root);
            if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Invalid report directory");
            return root;
        } catch (IOException failure) {
            throw BusinessRuleException.unavailable("REPORT_STORAGE_UNAVAILABLE",
                    "مساحة حفظ التقارير غير متاحة حالياً.");
        }
    }

    public Path destination(UUID key, String mediaType) {
        if (key == null) throw new IllegalArgumentException("Missing artifact key");
        String extension = switch (mediaType) {
            case "application/pdf" -> ".pdf";
            case "application/zip" -> ".zip";
            default -> throw new IllegalArgumentException("Invalid artifact media type");
        };
        return directory().resolve("rowad-report-" + key + extension);
    }

    public Path newDestination(UUID key) {
        // The writer chooses PDF or ZIP after planning; its output is renamed to the actual extension.
        return destination(key, "application/pdf");
    }

    public Path publish(Path rendered, UUID key, String mediaType) {
        Path desired = destination(key, mediaType);
        if (rendered.equals(desired)) return desired;
        try {
            return Files.move(rendered, desired);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not publish report artifact", failure);
        }
    }

    public Path readable(UUID key, String mediaType, long expectedBytes) {
        Path file = destination(key, mediaType);
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(file) != expectedBytes)
                throw new IOException("Missing or changed report artifact");
            return file;
        } catch (IOException failure) {
            throw BusinessRuleException.unavailable("REPORT_FILE_UNAVAILABLE",
                    "ملف التقرير غير متاح حالياً.");
        }
    }

    public void delete(UUID key, String mediaType) {
        if (!isConfigured()) return;
        Path file = destination(key, mediaType);
        try { if (!Files.isSymbolicLink(file)) Files.deleteIfExists(file); }
        catch (IOException ignored) { /* bounded orphan sweep retries later */ }
    }

    /** Deletes at most limit old files with our exact names and no live DB reference. */
    public int cleanupOrphans(ReportJobRepository jobs, int limit) {
        if (!isConfigured()) return 0;
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("Invalid cleanup bound");
        int removed = 0;
        int inspected = 0;
        Instant cutoff = Instant.now().minus(24, ChronoUnit.HOURS);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory(), "rowad-report-*")) {
            for (Path file : files) {
                if (removed >= limit || inspected++ >= 1000) break;
                String name = file.getFileName().toString();
                Matcher artifact = ARTIFACT.matcher(name);
                Matcher partial = PARTIAL.matcher(name);
                if (!artifact.matches() && !partial.matches()) continue;
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || !Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS)
                                .toInstant().isBefore(cutoff)) continue;
                if (artifact.matches() && jobs.isReferenced(UUID.fromString(artifact.group(1))))
                    continue;
                if (partial.matches() && jobs.isReferenced(UUID.fromString(partial.group(1))))
                    continue;
                Files.deleteIfExists(file);
                removed++;
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Report orphan cleanup failed", failure);
        }
        return removed;
    }
}
