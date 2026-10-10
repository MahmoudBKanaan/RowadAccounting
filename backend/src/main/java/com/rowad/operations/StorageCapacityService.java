package com.rowad.operations;

import com.rowad.tasks.files.UploadPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Upload admission against measured host space and a configured DB growth budget. */
@Component
public final class StorageCapacityService {
    private static final Logger LOG = LoggerFactory.getLogger(StorageCapacityService.class);
    // Two streams may temporarily occupy both multipart spool and staging files.
    private static final long TWO_TRANSIENT_UPLOADS = 2 *
            (UploadPolicy.MAX_MULTIPART_REQUEST_BYTES + UploadPolicy.MAX_FILE_BYTES);
    private final Probe probe;
    private final long hostReserve;
    private final long backupForecast;
    private final long databaseBudget;
    private final long databaseForecast;
    private final AtomicReference<Level> lastLevel = new AtomicReference<>();

    public enum Level { NORMAL, WARNING, CRITICAL, BLOCKED }
    public record Snapshot(long hostTotalBytes, long hostUsableBytes,
            long stagedBytes, long finalizedBytes, long databaseBytes,
            Level level, String messageAr, long uploadTotalBytes,
            long uploadUsableBytes) {}
    public record UploadView(Level level, String messageAr) {}
    public record Budget(long hostReserveBytes, long backupForecastBytes,
            long databaseBudgetBytes) {}
    record Measurement(long hostTotal, long hostUsable, long uploadTotal,
            long uploadUsable, long staged, long finalized, long database) {
        Measurement(long total, long usable, long staged, long finalized, long database) {
            this(total, usable, total, usable, staged, finalized, database);
        }
    }
    interface Probe { Measurement read() throws IOException; }

    @Autowired
    public StorageCapacityService(@Value("${rowad.upload.root:}") String uploadRoot,
            @Value("${rowad.storage.host-reserve-bytes:50000000000}") long hostReserve,
            @Value("${rowad.storage.backup-forecast-bytes:21474836480}") long backupForecast,
            @Value("${rowad.storage.database-budget-bytes:10737418240}") long databaseBudget,
            @Value("${rowad.storage.database-forecast-bytes:1048576}") long databaseForecast,
            JdbcTemplate jdbc, HostStatusReader host) {
        this(() -> {
            Path root = Path.of(uploadRoot).toAbsolutePath().normalize();
            var store = Files.getFileStore(root);
            Long staged = jdbc.queryForObject("SELECT COALESCE(SUM(byte_size),0) "
                    + "FROM temporary_upload WHERE state IN ('STAGING','STAGED')", Long.class);
            Long finalized = jdbc.queryForObject("SELECT COALESCE(SUM(byte_size),0) "
                    + "FROM file_object WHERE purged_at IS NULL", Long.class);
            Long database = jdbc.queryForObject("SELECT pg_database_size(current_database())",
                    Long.class);
            if (staged == null || finalized == null || database == null) {
                throw new IOException("Storage measurement missing");
            }
            long uploadTotal = store.getTotalSpace();
            long uploadUsable = store.getUsableSpace();
            long hostTotal = uploadTotal;
            long hostUsable = uploadUsable;
            if (host.configured()) {
                HostStatusReader.Status measuredHost = host.read();
                if (!measuredHost.current()) throw new IOException("Host measurement unavailable");
                hostTotal = measuredHost.diskTotalBytes();
                hostUsable = measuredHost.diskUsableBytes();
            }
            return new Measurement(hostTotal, hostUsable, uploadTotal, uploadUsable,
                    staged, finalized, database);
        }, hostReserve, backupForecast, databaseBudget, databaseForecast);
    }

    StorageCapacityService(Probe probe, long hostReserve, long backupForecast,
            long databaseBudget, long databaseForecast) {
        if (hostReserve < 0 || backupForecast < 0 || databaseBudget < 1
                || databaseForecast < 0) throw new IllegalArgumentException("Invalid storage budget");
        this.probe = probe;
        this.hostReserve = hostReserve;
        this.backupForecast = backupForecast;
        this.databaseBudget = databaseBudget;
        this.databaseForecast = databaseForecast;
    }

    public Snapshot snapshot() {
        try {
            Measurement m = probe.read();
            if (m.hostTotal() <= 0 || m.hostUsable() < 0 || m.hostUsable() > m.hostTotal()
                    || m.uploadTotal() <= 0 || m.uploadUsable() < 0
                    || m.uploadUsable() > m.uploadTotal()
                    || m.staged() < 0 || m.finalized() < 0 || m.database() < 0) {
                throw new IOException("Invalid storage measurement");
            }
            long required = Math.addExact(Math.addExact(hostReserve, backupForecast),
                    TWO_TRANSIENT_UPLOADS);
            boolean warning80 = m.hostUsable() <= m.hostTotal() / 5
                    || m.uploadUsable() <= m.uploadTotal() / 5
                    || ratioReached(m.database(), databaseBudget, 8);
            boolean critical90 = m.hostUsable() <= m.hostTotal() / 10
                    || m.uploadUsable() <= m.uploadTotal() / 10
                    || ratioReached(m.database(), databaseBudget, 9);
            Level level = m.hostUsable() <= required || m.uploadUsable() <= required
                    || m.database() >= databaseBudget
                    || databaseBudget - m.database() <= databaseForecast
                    ? Level.BLOCKED
                    : critical90 ? Level.CRITICAL
                    : warning80 ? Level.WARNING : Level.NORMAL;
            String message = switch (level) {
                case NORMAL -> "";
                case WARNING -> "تجاوز استخدام التخزين ٨٠٪. راجع السعة والنسخ الاحتياطي.";
                case CRITICAL -> "تجاوز استخدام التخزين ٩٠٪. السعة المتبقية حرجة.";
                case BLOCKED -> (critical90 ? "تجاوز استخدام التخزين ٩٠٪. "
                        : warning80 ? "تجاوز استخدام التخزين ٨٠٪. " : "")
                        + "التخزين لا يكفي لحماية مساحة النظام والنسخ الاحتياطي. توقّف رفع الملفات الجديدة واتصل بالمسؤول.";
            };
            Level previous = lastLevel.getAndSet(level);
            if (previous != level) LOG.warn("event=storage_level level={} hostFreeBytes={} "
                    + "databaseBytes={}", level, m.hostUsable(), m.database());
            return new Snapshot(m.hostTotal(), m.hostUsable(), m.staged(),
                    m.finalized(), m.database(), level, message,
                    m.uploadTotal(), m.uploadUsable());
        } catch (Exception failure) {
            LOG.warn("event=storage_measurement_failed type={}", failure.getClass().getSimpleName());
            return new Snapshot(0, 0, 0, 0, 0, Level.BLOCKED,
                    "تعذر التحقق من سعة التخزين. توقّف رفع الملفات الجديدة واتصل بالمسؤول.",
                    0, 0);
        }
    }

    public UploadView uploadView() {
        Snapshot state = snapshot();
        return new UploadView(state.level(), state.messageAr());
    }

    public Budget budget() {
        return new Budget(hostReserve, backupForecast, databaseBudget);
    }

    public void requireNewUpload() {
        Snapshot state = snapshot();
        if (state.level() == Level.BLOCKED) {
            throw BusinessRuleException.unavailable("STORAGE_RESERVE", state.messageAr());
        }
    }

    private static boolean ratioReached(long used, long budget, int tenths) {
        return BigInteger.valueOf(used).multiply(BigInteger.TEN)
                .compareTo(BigInteger.valueOf(budget).multiply(
                        BigInteger.valueOf(tenths))) >= 0;
    }
}
