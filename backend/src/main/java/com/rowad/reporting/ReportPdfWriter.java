package com.rowad.reporting;

import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.documents.render.TrustedSnapshotHtmlPolicy;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Writes only the immutable, bounded input saved at export creation. */
@Component
public final class ReportPdfWriter {
    public static final int MAX_ROWS_PER_PDF = 2_000;
    private static final String ROOT = "/documents/reports/";
    private static final ZoneId RIYADH = ZoneId.of("Asia/Riyadh");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm")
            .withZone(RIYADH);
    private static final String CSS = resource("print.css");
    private static final String FONT = Base64.getEncoder().encodeToString(bytes(
            "/documents/templates/v1/Almarai-Regular.ttf"));
    private static final String BOLD = Base64.getEncoder().encodeToString(bytes(
            "/documents/templates/v1/Almarai-Bold.ttf"));

    public record Result(Path file, String mediaType, int partCount, long rowCount,
            long byteSize, String sha256) {}
    @FunctionalInterface public interface Progress { void partCompleted(int completed, int total); }
    private record Input(String type, UUID requester, Map<String, Object> manifest,
            long rowCount, int spoolParts) {}
    private record Chunk(int rowCount, String json) {}
    private record Template(String title, String note, String identifier) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ReportRegistry registry;
    private final LocalPdfRenderer renderer;

    public ReportPdfWriter(JdbcTemplate jdbc, ObjectMapper json, ReportRegistry registry,
            LocalPdfRenderer renderer) {
        this.jdbc = jdbc;
        this.json = json;
        this.registry = registry;
        this.renderer = renderer;
    }

    /** The caller supplies an unused local destination; no incomplete output is published. */
    public Result write(UUID jobId, Path destination) {
        return write(jobId, destination, (completed, total) -> {});
    }

    public Result write(UUID jobId, Path destination, Progress progress) {
        Objects.requireNonNull(jobId);
        Objects.requireNonNull(destination);
        Objects.requireNonNull(progress);
        Path absolute = destination.toAbsolutePath().normalize();
        if (!Files.isDirectory(absolute.getParent()) || Files.exists(absolute))
            throw new IllegalArgumentException("Report output path must be new in an existing directory");
        Input input = load(jobId);
        ReportRegistry.Definition definition = registry.require(input.type());
        Template template = template(input.type());
        if (!template.title().equals(definition.label())
                || !template.title().equals(text(input.manifest().get("title")))
                || !input.type().equals(text(input.manifest().get("type")))
                || !input.requester().toString().equals(text(input.manifest().get("requesterId")))
                || number(input.manifest().get("totalElements")) != input.rowCount())
            throw new IllegalStateException("Report spool manifest does not match the job");
        if (input.rowCount() < 0 || input.rowCount() > ReportExportService.MAX_ROWS
                || input.spoolParts() < 0 || input.spoolParts() > 1_000)
            throw new IllegalStateException("Report spool exceeds its bounds");
        Instant generatedAt = Instant.now();
        List<Integer> plan = plan(jobId, input, definition, template, generatedAt, progress);
        int expectedPdfs = plan.size();
        boolean zipped = expectedPdfs > 1;
        Path temporary;
        try {
            String prefix = absolute.getFileName().toString().replaceFirst("\\.[^.]+$", "") + "-";
            temporary = Files.createTempFile(absolute.getParent(), prefix, ".partial");
        }
        catch (IOException failure) { throw new IllegalStateException("Report output cannot be created", failure); }
        try {
            List<Map<String, Object>> partManifest = new ArrayList<>();
            Map<String, BigDecimal> allSums = new LinkedHashMap<>();
            long seen = 0;
            int pdfNumber = 0;
            List<Map<String, Object>> pending = new ArrayList<>(MAX_ROWS_PER_PDF);
            try (OutputStream file = Files.newOutputStream(temporary);
                    ZipOutputStream zip = zipped ? new ZipOutputStream(file, StandardCharsets.UTF_8) : null) {
                for (int spool = 0; spool < input.spoolParts(); spool++) {
                    List<Map<String, Object>> rows = readChunk(jobId, spool);
                    if (seen + rows.size() > input.rowCount())
                        throw new IllegalStateException("Report spool has extra rows");
                    for (Map<String, Object> row : rows) {
                        pending.add(row);
                        seen++;
                        if (pending.size() == plan.get(pdfNumber)) {
                            pdfNumber = emit(input, definition, template, generatedAt,
                                    pending, seen - pending.size() + 1, pdfNumber, expectedPdfs,
                                    zip, file, partManifest, allSums);
                            progress.partCompleted(pdfNumber, expectedPdfs);
                            pending.clear();
                        }
                    }
                }
                if (seen != input.rowCount()) throw new IllegalStateException("Report spool is incomplete");
                if (!pending.isEmpty() || seen == 0) {
                    pdfNumber = emit(input, definition, template, generatedAt,
                            pending, seen - pending.size() + 1, pdfNumber, expectedPdfs,
                            zip, file, partManifest, allSums);
                    progress.partCompleted(pdfNumber, expectedPdfs);
                }
                if (pdfNumber != expectedPdfs) throw new IllegalStateException("Report PDF part count mismatch");
                if (zipped) {
                    Map<String, Object> manifest = new LinkedHashMap<>(input.manifest());
                    manifest.put("generatedAt", generatedAt.toString());
                    manifest.put("complete", true);
                    manifest.put("pdfPartCount", expectedPdfs);
                    manifest.put("rowCount", seen);
                    manifest.put("parts", partManifest);
                    manifest.put("additiveRowTotals", decimalStrings(allSums));
                    zip.putNextEntry(new ZipEntry("manifest.json"));
                    zip.write(json.writeValueAsBytes(manifest));
                    zip.closeEntry();
                }
            }
            long size = Files.size(temporary);
            String digest = sha256(temporary);
            Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE);
            return new Result(absolute, zipped ? "application/zip" : "application/pdf",
                    expectedPdfs, seen, size, digest);
        } catch (Exception failure) {
            try { Files.deleteIfExists(temporary); } catch (IOException ignored) { /* original error */ }
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Report PDF creation failed", failure);
        }
    }

    /** Plans from actual escaped HTML size, so long but valid rows get smaller PDFs. */
    private List<Integer> plan(UUID jobId, Input input, ReportRegistry.Definition definition,
            Template template, Instant generatedAt, Progress progress) {
        List<Integer> sizes = new ArrayList<>();
        List<Map<String, Object>> pending = new ArrayList<>(MAX_ROWS_PER_PDF);
        long seen = 0;
        for (int spool = 0; spool < input.spoolParts(); spool++) {
            if (spool % 25 == 0) progress.partCompleted(0, 1);
            List<Map<String, Object>> rows = readChunk(jobId, spool);
            if (seen + rows.size() > input.rowCount())
                throw new IllegalStateException("Report spool has extra rows");
            for (Map<String, Object> row : rows) {
                pending.add(row);
                seen++;
                if (pending.size() == MAX_ROWS_PER_PDF) {
                    planGroup(input, definition, template, generatedAt, pending,
                            seen - pending.size() + 1, sizes);
                    pending.clear();
                }
            }
        }
        if (seen != input.rowCount()) throw new IllegalStateException("Report spool is incomplete");
        if (!pending.isEmpty() || seen == 0)
            planGroup(input, definition, template, generatedAt, pending,
                    seen - pending.size() + 1, sizes);
        if (sizes.isEmpty() || sizes.size() > 1_000)
            throw new IllegalStateException("Report part count exceeds its bound");
        return sizes;
    }

    private void planGroup(Input input, ReportRegistry.Definition definition, Template template,
            Instant generatedAt, List<Map<String, Object>> rows, long firstRow,
            List<Integer> sizes) {
        // The spool can contain up to 900 kB of JSON per 100 rows. Avoid
        // building a very large escaped HTML string before deciding to split.
        boolean tooLarge = json.writeValueAsBytes(rows).length > 5_000_000;
        if (!tooLarge) {
            String candidate = html(input, definition, template, generatedAt, rows,
                    firstRow, sizes.size() + 1, 1_000, additiveSums(input.type(), rows));
            tooLarge = candidate.getBytes(StandardCharsets.UTF_8).length
                    > TrustedSnapshotHtmlPolicy.MAX_HTML_BYTES - 500_000;
        }
        if (!tooLarge) {
            sizes.add(rows.size());
            return;
        }
        if (rows.size() <= 1) throw new IllegalStateException("One report row exceeds HTML limit");
        int middle = rows.size() / 2;
        planGroup(input, definition, template, generatedAt, rows.subList(0, middle),
                firstRow, sizes);
        planGroup(input, definition, template, generatedAt, rows.subList(middle, rows.size()),
                firstRow + middle, sizes);
    }

    private List<Map<String, Object>> readChunk(UUID jobId, int spool) {
        Chunk chunk = jdbc.queryForObject("SELECT row_count,rows_json::text FROM "
                + "report_job_dataset_part WHERE job_id=? AND part_number=?",
                (rs, row) -> new Chunk(rs.getInt(1), rs.getString(2)), jobId, spool);
        if (chunk == null) throw new IllegalStateException("Missing report spool part");
        List<Map<String, Object>> rows = rows(chunk.json());
        if (rows.size() != chunk.rowCount() || rows.isEmpty() || rows.size() > 100)
            throw new IllegalStateException("Invalid report spool part");
        return rows;
    }

    private int emit(Input input, ReportRegistry.Definition definition, Template template,
            Instant generatedAt, List<Map<String, Object>> rows, long firstRow,
            int previous, int expected, ZipOutputStream zip, OutputStream file,
            List<Map<String, Object>> parts, Map<String, BigDecimal> allSums) throws IOException {
        int number = previous + 1;
        Map<String, BigDecimal> sums = additiveSums(input.type(), rows);
        sums.forEach((key, value) -> allSums.merge(key, value, BigDecimal::add));
        byte[] pdf = renderer.renderReportHtml(html(input, definition, template, generatedAt,
                rows, firstRow, number, expected, sums));
        String name = String.format(java.util.Locale.ROOT, "part-%03d.pdf", number);
        if (zip == null) file.write(pdf);
        else {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(pdf);
            zip.closeEntry();
        }
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("file", name);
        part.put("number", number);
        part.put("firstRow", firstRow);
        part.put("lastRow", firstRow + rows.size() - 1);
        part.put("rowCount", rows.size());
        part.put("additiveRowTotals", decimalStrings(sums));
        part.put("sha256", HexFormat.of().formatHex(digest(pdf)));
        parts.add(part);
        return number;
    }

    private String html(Input input, ReportRegistry.Definition definition, Template template,
            Instant generatedAt, List<Map<String, Object>> rows, long firstRow,
            int part, int totalParts, Map<String, BigDecimal> sums) {
        Map<String, Object> manifest = input.manifest();
        StringBuilder out = new StringBuilder(100_000);
        out.append("<!doctype html><html lang=\"ar\" dir=\"rtl\"><head>"
                + "<meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" "
                + "content=\"default-src 'none'; font-src data:; style-src 'unsafe-inline'\">"
                + "<title>").append(escape(template.title())).append("</title><style>")
                .append("@font-face{font-family:Almarai;src:url(data:font/ttf;base64,")
                .append(FONT).append(") format('truetype');font-weight:400}")
                .append("@font-face{font-family:Almarai;src:url(data:font/ttf;base64,")
                .append(BOLD).append(") format('truetype');font-weight:700}")
                .append(CSS).append("</style></head><body><main><header><h1>")
                .append(escape(template.title())).append("</h1><p>")
                .append(escape(template.note())).append("</p></header><section class=\"meta\">");
        meta(out, "أساس التاريخ", text(manifest.get("dateBasisLabel")));
        meta(out, "وقت إنشاء الملف", DATE.format(generatedAt));
        meta(out, "وقت تثبيت البيانات", date(text(manifest.get("asOf"))));
        meta(out, "أصدره", text(manifest.get("requesterName")));
        meta(out, "عدد السجلات", Long.toString(input.rowCount()));
        meta(out, "جزء", part + " من " + totalParts);
        out.append("</section><section><h2>عوامل التصفية النشطة</h2><dl>");
        Map<String, Object> descriptions = map(manifest.get("filterDescription"));
        if (descriptions.isEmpty()) out.append("<dt>التصفية</dt><dd>لا توجد عوامل إضافية</dd>");
        else descriptions.forEach((key, value) -> {
            out.append("<dt>").append(escape(key)).append("</dt><dd>")
                    .append(escape(text(value))).append("</dd>");
        });
        Map<String, Object> filters = map(manifest.get("filters"));
        for (String key : List.of("from", "to")) if (filters.containsKey(key))
            out.append("<dt>").append(key.equals("from") ? "من" : "إلى")
                    .append("</dt><dd><bdi dir=\"ltr\">")
                    .append(escape(text(filters.get(key)))).append("</bdi></dd>");
        out.append("</dl></section><section><h2>إجماليات التقرير الكامل</h2><dl>");
        Map<String, Object> totals = map(manifest.get("totals"));
        for (ReportRegistry.Field field : definition.summaries()) {
            out.append("<dt>").append(escape(field.label())).append("</dt><dd>")
                    .append(value(totals.get(field.key()), field.key())).append("</dd>");
        }
        out.append("</dl></section><section><h2>تفاصيل الجزء ").append(part)
                .append("</h2><table><thead><tr><th class=\"sequence\">م</th>");
        for (ReportRegistry.Field field : definition.columns())
            out.append("<th>").append(escape(field.label())).append("</th>");
        out.append("</tr></thead><tbody>");
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            out.append("<tr><td class=\"sequence\">").append(firstRow + i).append("</td>");
            for (int c = 0; c < definition.columns().size(); c++) {
                ReportRegistry.Field field = definition.columns().get(c);
                out.append("<td>").append(value(row.get(field.key()), field.key()));
                if (c == 0 && row.get("id") != null)
                    out.append("<small>").append(escape(template.identifier())).append(": ")
                            .append(escape(text(row.get("id")))).append("</small>");
                out.append("</td>");
            }
            out.append("</tr>");
        }
        out.append("</tbody></table></section><section class=\"part-total\"><h2>مجاميع صفوف هذا الجزء</h2><dl>");
        out.append("<dt>عدد الصفوف</dt><dd>").append(rows.size()).append("</dd>");
        sums.forEach((key, sum) -> out.append("<dt>").append(escape(label(definition, key)))
                .append("</dt><dd>").append(escape(sum.toPlainString())).append("</dd>"));
        out.append("</dl></section><footer>تقرير تشغيلي داخلي — ")
                .append(escape(template.note())).append("</footer></main></body></html>");
        return out.toString();
    }

    private Input load(UUID id) {
        return jdbc.queryForObject("SELECT j.report_type,j.requester_id,d.manifest_json::text,"
                + "d.row_count,d.part_count FROM report_job j JOIN report_job_dataset d "
                + "ON d.job_id=j.id WHERE j.id=? AND d.discard_after>CURRENT_TIMESTAMP",
                (rs, row) -> new Input(key(rs.getString(1)), rs.getObject(2, UUID.class),
                        map(json.readValue(rs.getString(3), Map.class)), rs.getLong(4), rs.getInt(5)), id);
    }

    private List<Map<String, Object>> rows(String raw) {
        Object parsed = json.readValue(raw, List.class);
        if (!(parsed instanceof List<?> list)) throw new IllegalStateException("Invalid spool rows");
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) result.add(map(item));
        return result;
    }

    private static Template template(String key) {
        Properties props = new Properties();
        try (var reader = new java.io.InputStreamReader(
                Objects.requireNonNull(ReportPdfWriter.class.getResourceAsStream(ROOT + key + ".properties")),
                StandardCharsets.UTF_8)) { props.load(reader); }
        catch (IOException failure) { throw new IllegalStateException("Report template missing", failure); }
        return new Template(Objects.requireNonNull(props.getProperty("title")),
                Objects.requireNonNull(props.getProperty("note")),
                Objects.requireNonNull(props.getProperty("identifier")));
    }

    private static String key(String type) {
        return switch (ReportType.valueOf(type)) {
            case ORDER_REGISTER -> "order-register";
            case CURRENT_FINANCIAL_POSITION -> "current-financial-position";
            case PAYMENT_REFUND_ACTIVITY -> "payment-refund-activity";
            case SALES_BY_EMPLOYEE -> "sales-by-employee";
            case PRODUCTS_AND_SERVICES -> "products-services";
            case INTERNAL_VAT_SUMMARY -> "internal-vat";
            case TASK_OVERVIEW -> "task-overview";
            case TECHNICIAN_ACTIVITY -> "technician-activity";
        };
    }

    private static Set<String> additiveFields(String type) {
        return switch (type) {
            case "order-register" -> Set.of("gross", "net", "vat", "discount");
            case "current-financial-position" -> Set.of("orderCount", "gross");
            case "payment-refund-activity" -> Set.of("signedGross");
            case "sales-by-employee" -> Set.of("orderCount", "createdValue", "issuedValue",
                    "paidValue", "pendingValue", "refundedValue", "discount");
            case "products-services" -> Set.of("net", "vat", "gross", "discount");
            case "internal-vat" -> Set.of("net", "vat", "gross");
            case "task-overview" -> Set.of();
            case "technician-activity" -> Set.of("startedCount", "completedCount",
                    "failedCount", "activeCount");
            default -> throw new IllegalArgumentException("Unknown report type");
        };
    }

    private static Map<String, BigDecimal> additiveSums(String type, List<Map<String, Object>> rows) {
        Map<String, BigDecimal> sums = new LinkedHashMap<>();
        for (String key : additiveFields(type)) {
            BigDecimal sum = BigDecimal.ZERO;
            for (Map<String, Object> row : rows) {
                Object value = row.get(key);
                if (value == null) continue;
                try { sum = sum.add(new BigDecimal(text(value))); }
                catch (NumberFormatException failure) {
                    throw new IllegalStateException("Non-numeric additive report value", failure);
                }
            }
            sums.put(key, sum);
        }
        return sums;
    }

    private static Map<String, String> decimalStrings(Map<String, BigDecimal> values) {
        Map<String, String> result = new LinkedHashMap<>();
        values.forEach((key, value) -> result.put(key, value.toPlainString()));
        return result;
    }

    private static String label(ReportRegistry.Definition definition, String key) {
        return definition.columns().stream().filter(field -> field.key().equals(key))
                .map(ReportRegistry.Field::label).findFirst().orElse(key);
    }

    private static void meta(StringBuilder html, String label, String value) {
        html.append("<div><b>").append(escape(label)).append("</b><span>")
                .append(value.matches("[0-9]{4}[-/].*") || value.matches("[0-9]+")
                        ? "<bdi dir=\"ltr\">" + escape(value) + "</bdi>" : escape(value))
                .append("</span></div>");
    }

    private static String value(Object value, String key) {
        if (value == null) return "—";
        if (value instanceof Boolean bool) return bool ? "نعم" : "لا";
        if (value instanceof Map<?, ?> map) {
            StringBuilder out = new StringBuilder();
            map.forEach((unit, quantity) -> {
                if (!out.isEmpty()) out.append("، ");
                out.append(escape(text(unit))).append(": ").append(escape(text(quantity)));
            });
            return out.toString();
        }
        if (value instanceof List<?> list) return escape(String.join("، ", list.stream().map(
                ReportPdfWriter::text).toList()));
        String raw = text(value);
        if ("status".equals(key) || "eventType".equals(key) || "source".equals(key))
            raw = arabicState(raw);
        if (key.endsWith("At") || "occurredAt".equals(key))
            return "<bdi dir=\"ltr\">" + escape(date(raw)) + "</bdi>";
        if (raw.matches("-?[0-9]+(?:\\.[0-9]+)?") || raw.matches("[0-9]{8}"))
            return "<bdi dir=\"ltr\">" + escape(raw) + "</bdi>";
        return escape(raw);
    }

    private static String arabicState(String raw) {
        return switch (raw) {
            case "PENDING_PAYMENT" -> "بانتظار السداد";
            case "PARTIALLY_PAID" -> "مدفوع جزئياً";
            case "PAID" -> "مدفوع";
            case "REFUNDED" -> "مسترد";
            case "CREATED" -> "جديدة";
            case "IN_PROGRESS" -> "قيد التنفيذ";
            case "COMPLETED" -> "مكتملة";
            case "FAILED" -> "فاشلة";
            case "PAYMENT" -> "سداد";
            case "REFUND" -> "استرداد";
            case "ORIGINAL_ISSUED" -> "الفواتير المصدرة أصلاً";
            case "CURRENT_NON_REFUNDED" -> "الفواتير غير المستردة حالياً";
            default -> raw;
        };
    }

    private static String date(String raw) {
        try { return DATE.format(Instant.parse(raw)); }
        catch (RuntimeException ignored) { return raw; }
    }

    private static String escape(String raw) {
        return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;")
                .replace("\r", " ").replace("\n", " ");
    }

    private static String text(Object value) { return value == null ? "" : value.toString(); }
    private static long number(Object value) {
        if (value instanceof Number numeric) return numeric.longValue();
        throw new IllegalStateException("Invalid report count");
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> source))
            throw new IllegalStateException("Invalid report manifest/row object");
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, item) -> {
            if (!(key instanceof String name)) throw new IllegalStateException("Invalid report key");
            result.put(name, item);
        });
        return result;
    }

    private static String resource(String name) {
        return new String(bytes(ROOT + name), StandardCharsets.UTF_8);
    }
    private static byte[] bytes(String name) {
        try (var stream = Objects.requireNonNull(ReportPdfWriter.class.getResourceAsStream(name))) {
            return stream.readAllBytes();
        } catch (IOException failure) { throw new IllegalStateException("Report asset read failed", failure); }
    }
    private static byte[] digest(byte[] data) {
        try { return MessageDigest.getInstance("SHA-256").digest(data); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
    private static String sha256(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            for (int read; (read = input.read(buffer)) != -1;) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
}
