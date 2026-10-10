package com.rowad.reporting;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.IdempotencyService;
import com.rowad.shared.validation.ApiInputException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Materializes every export row before the queue entry becomes visible. */
@Service
public class ReportExportService {
    public static final int PAGE_SIZE = 100;
    public static final long MAX_ROWS = 100_000;
    public static final long MAX_DATASET_BYTES = 128L * 1024 * 1024;
    public static final long MAX_QUEUED_BYTES = 512L * 1024 * 1024;
    public static final int MAX_ACTIVE_JOBS = 32;
    private static final int MAX_PART_BYTES = 900_000;
    private static final int MAX_MANIFEST_BYTES = 200_000;

    private final AuthorizationPolicy authorization;
    private final IdempotencyService idempotency;
    private final ReportRegistry registry;
    private final ReportQueryDispatcher dispatcher;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ReportExportService(AuthorizationPolicy authorization,
            IdempotencyService idempotency, ReportRegistry registry,
            ReportQueryDispatcher dispatcher, JdbcTemplate jdbc, ObjectMapper json) {
        this.authorization = authorization;
        this.idempotency = idempotency;
        this.registry = registry;
        this.dispatcher = dispatcher;
        this.jdbc = jdbc;
        this.json = json;
    }

    public record Created(UUID id, String state, Instant asOf, long rowCount) {}

    @Transactional(isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public CommandResult create(String type, Map<String, ?> requestedFilters, String key) {
        // The first statement both takes the snapshot and serializes export admission.
        // A concurrent creator receives a retryable response instead of racing the quota.
        Boolean admitted = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(6801601::bigint)", Boolean.class);
        if (!Boolean.TRUE.equals(admitted)) throw BusinessRuleException.throttled(
                "REPORT_EXPORT_BUSY", "يجري تجهيز طلب تصدير آخر. حاول مرة أخرى بعد قليل.");
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        authorization.requireReportExport(actor);
        if (type == null || type.isBlank()) throw ApiInputException.malformed(
                "REPORT_TYPE_REQUIRED", "نوع التقرير مطلوب.");
        ReportRegistry.Definition definition = registry.require(type);
        if (requestedFilters == null) throw ApiInputException.malformed(
                "REPORT_FILTERS_REQUIRED", "عوامل التصفية مطلوبة.");
        Map<String, String> rawFilters = new LinkedHashMap<>();
        requestedFilters.forEach((filterKey, value) -> {
            if (!(value instanceof String text)) throw ApiInputException.malformed(
                    "MALFORMED_REPORT_FILTER", "قيمة عامل التصفية يجب أن تكون نصاً.");
            rawFilters.put(filterKey, text);
        });
        if (rawFilters.containsKey("page") || rawFilters.containsKey("size")) {
            throw ApiInputException.invalid("EXPORT_PAGE_NOT_ALLOWED",
                    "التصدير يشمل جميع السجلات المطابقة، دون رقم صفحة أو حجم صفحة.");
        }
        ReportFilter parsed = ReportFilter.parse(definition, rawFilters);
        Map<String, String> filters = canonicalFilters(parsed);
        byte[] filterBytes = json.writeValueAsBytes(filters);
        if (filterBytes.length > 16_000) throw BusinessRuleException.tooLarge(
                "REPORT_FILTERS_TOO_LARGE", "عوامل تصفية التقرير كبيرة جداً.");

        return idempotency.execute(CommandOperation.REPORTS_EXPORT, key, null,
                Map.of("type", type, "filters", filters),
                checked -> authorization.requireReportExport(checked),
                () -> materialize(definition, parsed, filters, actor.id()));
    }

    private CommandResult materialize(ReportRegistry.Definition definition,
            ReportFilter parsed, Map<String, String> filters, UUID requester) {
        int active = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT count(*) FROM report_job WHERE state IN ('PENDING','RETRY','RUNNING') "
                + "AND id IN (SELECT job_id FROM report_job_dataset "
                + "WHERE discard_after > CURRENT_TIMESTAMP)", Integer.class));
        if (active >= MAX_ACTIVE_JOBS) throw BusinessRuleException.throttled(
                "REPORT_EXPORT_QUEUE_FULL", "قائمة تجهيز التقارير ممتلئة. حاول مرة أخرى لاحقاً.");
        long queuedBytes = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT coalesce(sum(byte_count),0) FROM report_job_dataset "
                + "WHERE discard_after > CURRENT_TIMESTAMP", Long.class));
        Instant asOf = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT transaction_timestamp()", Timestamp.class)).toInstant();
        ReportFilter pageFilter = page(parsed, 0);
        ReportResult first = dispatcher.read(definition, pageFilter);
        if (first.totalElements() > MAX_ROWS) throw tooLarge();

        UUID id = UUID.randomUUID();
        String requesterName = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT display_name FROM app_user WHERE id=?", String.class, requester));
        Map<String, Object> manifest = manifest(first, filters, requester, requesterName, asOf);
        byte[] manifestBytes = json.writeValueAsBytes(manifest);
        if (manifestBytes.length > MAX_MANIFEST_BYTES) throw tooLarge();
        long usedBytes = manifestBytes.length;
        // Even an empty export stores its manifest and consumes the queue budget.
        if (usedBytes > MAX_DATASET_BYTES || queuedBytes + usedBytes > MAX_QUEUED_BYTES)
            throw tooLarge();
        jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of) "
                + "VALUES (?,?,?,CAST(? AS jsonb),?)", id, requester,
                reportType(definition.key()).name(),
                json.writeValueAsString(filters), Timestamp.from(asOf));
        jdbc.update("INSERT INTO report_job_dataset(job_id,manifest_json,row_count,byte_count,"
                + "part_count,discard_after) VALUES (?,CAST(? AS jsonb),?,0,0,"
                + "CURRENT_TIMESTAMP + INTERVAL '24 hours')", id,
                new String(manifestBytes, StandardCharsets.UTF_8), first.totalElements());

        long materialized = 0;
        int part = 0;
        while (materialized < first.totalElements()) {
            ReportResult result = part == 0 ? first : dispatcher.read(definition, page(parsed, part));
            if (result.totalElements() != first.totalElements()
                    || !result.totals().equals(first.totals())
                    || result.rows().isEmpty()) {
                throw new IllegalStateException("Report snapshot changed during materialization");
            }
            byte[] rows = json.writeValueAsBytes(result.rows());
            if (rows.length > MAX_PART_BYTES || usedBytes + rows.length > MAX_DATASET_BYTES
                    || queuedBytes + usedBytes + rows.length > MAX_QUEUED_BYTES)
                throw tooLarge();
            jdbc.update("INSERT INTO report_job_dataset_part(job_id,part_number,rows_json,"
                    + "row_count) VALUES (?,?,CAST(? AS jsonb),?)", id, part,
                    new String(rows, StandardCharsets.UTF_8), result.rows().size());
            usedBytes += rows.length;
            materialized += result.rows().size();
            part++;
        }
        if (materialized != first.totalElements())
            throw new IllegalStateException("Report row count changed during materialization");
        jdbc.update("UPDATE report_job_dataset SET byte_count=?,part_count=? WHERE job_id=?",
                usedBytes, part, id);
        return new CommandResult(202, id, "/api/v1/report-jobs/" + id,
                json.writeValueAsString(new Created(id, "PENDING", asOf, materialized)));
    }

    private static ReportFilter page(ReportFilter source, int number) {
        return new ReportFilter(source.dateBasis(), source.from(), source.to(),
                source.values(), number, PAGE_SIZE);
    }

    private static Map<String, String> canonicalFilters(ReportFilter filter) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("dateBasis", filter.dateBasis());
        if (filter.from() != null) result.put("from", filter.from().toString());
        if (filter.to() != null) result.put("to", filter.to().toString());
        filter.values().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    private static Map<String, Object> manifest(ReportResult result,
            Map<String, String> filters, UUID requester, String requesterName, Instant asOf) {
        Map<String, Object> saved = new LinkedHashMap<>();
        saved.put("type", result.type());
        saved.put("title", result.title());
        saved.put("columns", result.columns());
        saved.put("summaries", result.summaries());
        saved.put("totals", result.totals());
        saved.put("filterDescription", result.filterDescription());
        saved.put("dateBasis", result.dateBasis());
        saved.put("dateBasisLabel", result.dateBasisLabel());
        saved.put("totalElements", result.totalElements());
        saved.put("filters", filters);
        saved.put("requesterId", requester.toString());
        saved.put("requesterName", requesterName);
        saved.put("asOf", asOf.toString());
        return saved;
    }

    private static ReportType reportType(String key) {
        return switch (key) {
            case "order-register" -> ReportType.ORDER_REGISTER;
            case "current-financial-position" -> ReportType.CURRENT_FINANCIAL_POSITION;
            case "payment-refund-activity" -> ReportType.PAYMENT_REFUND_ACTIVITY;
            case "sales-by-employee" -> ReportType.SALES_BY_EMPLOYEE;
            case "products-services" -> ReportType.PRODUCTS_AND_SERVICES;
            case "internal-vat" -> ReportType.INTERNAL_VAT_SUMMARY;
            case "task-overview" -> ReportType.TASK_OVERVIEW;
            case "technician-activity" -> ReportType.TECHNICIAN_ACTIVITY;
            default -> throw new IllegalArgumentException("Unknown report key");
        };
    }

    private static BusinessRuleException tooLarge() {
        return BusinessRuleException.tooLarge("REPORT_DATASET_TOO_LARGE",
                "نتائج التقرير أكبر من الحد المسموح للتصدير. ضيّق الفترة أو عوامل التصفية.");
    }
}
