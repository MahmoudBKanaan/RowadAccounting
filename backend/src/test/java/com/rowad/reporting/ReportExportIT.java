package com.rowad.reporting;

import com.rowad.documents.render.LocalPdfRenderer;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Frozen spool/output checks across every registered report, including rows beyond page one. */
class ReportExportIT {
    private final ObjectMapper json = JsonMapper.builder().build();
    private final ReportRegistry registry = new ReportRegistry();
    @TempDir Path directory;

    @Test void everyFamilyExportsZeroFewManyAndSplitResultsWithoutLosingAnIdentifier()
            throws Exception {
        for (ReportRegistry.Definition definition : registry.all()) {
            for (int count : new int[] {0, 3, 125, 2_001}) {
                List<Map<String, Object>> frozen = rows(definition, count);
                List<String> html = new ArrayList<>();
                LocalPdfRenderer renderer = mock(LocalPdfRenderer.class);
                when(renderer.renderReportHtml(anyString())).thenAnswer(invocation -> {
                    String value = invocation.getArgument(0);
                    html.add(value);
                    return "%PDF-1.7\nexport-matrix\n".getBytes(StandardCharsets.US_ASCII);
                });
                Path target = directory.resolve(definition.key() + "-" + count
                        + (count > 2_000 ? ".zip" : ".pdf"));
                ReportPdfWriter.Result result = new ReportPdfWriter(
                        new FrozenJdbc(definition, frozen), json, registry, renderer)
                        .write(UUID.randomUUID(), target);
                assertEquals(count, result.rowCount(), definition.key());
                assertEquals(count > 2_000 ? 2 : 1, result.partCount(), definition.key());
                assertTrue(Files.size(target) > 0);
                Set<String> actualIds = new HashSet<>();
                long tableRows = 0;
                for (String part : html) {
                    assertTrue(part.contains(definition.label()));
                    assertTrue(part.contains("أساس التاريخ"));
                    assertTrue(part.contains("عدد السجلات"));
                    assertTrue(part.contains("dir=\"rtl\""));
                    for (ReportRegistry.Field field : definition.columns())
                        assertTrue(part.contains(field.label()), definition.key() + ": " + field.key());
                    tableRows += occurrences(part, "<tr><td class=\"sequence\">");
                    for (int i = 1; i <= count; i++) {
                        String id = identifier(definition, i);
                        if (part.contains(id + "</small>"))
                            assertTrue(actualIds.add(id), "Duplicate exported ID: " + id);
                    }
                }
                assertEquals(count, tableRows, definition.key() + " table row count");
                assertEquals(count, actualIds.size(), definition.key() + " unique IDs");
                if (count > 2_000) {
                    Map<String, byte[]> entries = unzip(target);
                    assertEquals(Set.of("part-001.pdf", "part-002.pdf", "manifest.json"),
                            entries.keySet());
                    Map<?, ?> manifest = json.readValue(entries.get("manifest.json"), Map.class);
                    assertEquals(count, ((Number) manifest.get("rowCount")).intValue());
                    assertEquals(Boolean.TRUE, manifest.get("complete"));
                    List<?> parts = (List<?>) manifest.get("parts");
                    assertEquals(2_000, ((Number) ((Map<?, ?>) parts.get(0))
                            .get("rowCount")).intValue());
                    assertEquals(1, ((Number) ((Map<?, ?>) parts.get(1))
                            .get("rowCount")).intValue());
                    assertEquals(2_001L, ((Number) ((Map<?, ?>) parts.get(1))
                            .get("firstRow")).longValue());
                    Map<?, ?> sums = (Map<?, ?>) manifest.get("additiveRowTotals");
                    if (sums.containsKey("gross"))
                        assertEquals(new BigDecimal("115.00").multiply(BigDecimal.valueOf(count)),
                                new BigDecimal(sums.get("gross").toString()), definition.key());
                    if (sums.containsKey("signedGross"))
                        assertEquals(new BigDecimal("115.00"),
                                new BigDecimal(sums.get("signedGross").toString()));
                }
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ROWAD_RENDERER_JAR", matches = ".+")
    void everyTemplateProducesRealSearchableArabicPdf() throws Exception {
        Path output = System.getenv("ROWAD_REPORT_SAMPLE_DIR") == null
                ? directory : Path.of(System.getenv("ROWAD_REPORT_SAMPLE_DIR"));
        Files.createDirectories(output);
        try (LocalPdfRenderer renderer = new LocalPdfRenderer(System.getenv("ROWAD_RENDERER_JAR"))) {
            for (ReportRegistry.Definition definition : registry.all()) {
                String only = System.getenv("ROWAD_REPORT_ONLY_TYPE");
                if (only != null && !only.equals(definition.key())) continue;
                Path destination = output.resolve("16.05-" + definition.key() + ".pdf");
                Files.deleteIfExists(destination);
                if (System.getenv("ROWAD_REPORT_CAPTURE_HTML") != null) {
                    LocalPdfRenderer capture = mock(LocalPdfRenderer.class);
                    when(capture.renderReportHtml(anyString())).thenAnswer(invocation -> {
                        Files.writeString(output.resolve("16.05-" + definition.key() + ".html"),
                                invocation.getArgument(0));
                        return "%PDF-1.7\nmock\n".getBytes(StandardCharsets.US_ASCII);
                    });
                    new ReportPdfWriter(new FrozenJdbc(definition, rows(definition, 80)),
                            json, registry, capture).write(UUID.randomUUID(),
                                    directory.resolve(definition.key() + "-capture.pdf"));
                }
                long start = System.nanoTime();
                ReportPdfWriter.Result result = new ReportPdfWriter(
                        new FrozenJdbc(definition, rows(definition,
                                Integer.parseInt(System.getenv().getOrDefault(
                                        "ROWAD_REPORT_SAMPLE_ROWS", "80")))),
                        json, registry, renderer)
                        .write(UUID.randomUUID(), destination);
                System.out.printf("REPORT_RENDER type=%s rows=%d bytes=%d latencyMs=%d heapBytes=%d%n",
                        definition.key(), result.rowCount(), result.byteSize(),
                        (System.nanoTime() - start) / 1_000_000,
                        Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                assertTrue(result.rowCount() > 0);
                assertTrue(result.byteSize() > 1_000);
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ROWAD_RENDERER_JAR", matches = ".+")
    void realRendererProducesACompleteTwoPartZipBeyondTwoThousandRows() throws Exception {
        ReportRegistry.Definition definition = registry.require("order-register");
        Path output = System.getenv("ROWAD_REPORT_SAMPLE_DIR") == null
                ? directory : Path.of(System.getenv("ROWAD_REPORT_SAMPLE_DIR"));
        Files.createDirectories(output);
        Path destination = output.resolve("16.05-order-register-2001.zip");
        Files.deleteIfExists(destination);
        long start = System.nanoTime();
        try (LocalPdfRenderer renderer = new LocalPdfRenderer(System.getenv("ROWAD_RENDERER_JAR"))) {
            ReportPdfWriter.Result result = new ReportPdfWriter(
                    new FrozenJdbc(definition, rows(definition, 2_001)), json, registry, renderer)
                    .write(UUID.randomUUID(), destination);
            assertEquals("application/zip", result.mediaType());
            assertEquals(2_001, result.rowCount());
            assertEquals(2, result.partCount());
        }
        Map<String, byte[]> entries = unzip(destination);
        assertEquals(Set.of("part-001.pdf", "part-002.pdf", "manifest.json"), entries.keySet());
        assertTrue(new String(entries.get("part-001.pdf"), 0, 5,
                StandardCharsets.US_ASCII).equals("%PDF-"));
        assertTrue(new String(entries.get("part-002.pdf"), 0, 5,
                StandardCharsets.US_ASCII).equals("%PDF-"));
        System.out.printf("REPORT_RENDER type=order-register rows=2001 zipBytes=%d latencyMs=%d "
                + "heapBytes=%d%n", Files.size(destination),
                (System.nanoTime() - start) / 1_000_000,
                Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
    }

    private static String identifier(ReportRegistry.Definition definition, int index) {
        return definition.key() + "-row-" + String.format("%05d", index);
    }

    private List<Map<String, Object>> rows(ReportRegistry.Definition definition, int count) {
        List<Map<String, Object>> rows = new ArrayList<>(count);
        for (int index = 1; index <= count; index++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", identifier(definition, index));
            for (ReportRegistry.Field field : definition.columns())
                row.put(field.key(), "عميل الاختبار " + index);
            for (String key : List.of("gross", "net", "vat", "discount", "createdValue",
                    "issuedValue", "paidValue", "pendingValue", "refundedValue"))
                if (row.containsKey(key)) row.put(key, switch (key) {
                    case "gross" -> "115.00";
                    case "net" -> "100.00";
                    case "vat" -> "15.00";
                    default -> "1.00";
                });
            for (String key : List.of("orderCount", "startedCount", "completedCount",
                    "failedCount", "activeCount"))
                if (row.containsKey(key)) row.put(key, 1);
            row.put("signedGross", index % 2 == 0 ? "-115.00" : "115.00");
            rows.add(row);
        }
        return rows;
    }

    private Map<String, byte[]> unzip(Path path) throws Exception {
        Map<String, byte[]> result = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(Files.readAllBytes(path)), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
                result.put(entry.getName(), zip.readAllBytes());
        }
        return result;
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = 0; (at = source.indexOf(needle, at)) >= 0; at += needle.length()) count++;
        return count;
    }

    private final class FrozenJdbc extends JdbcTemplate {
        private final ReportRegistry.Definition definition;
        private final List<Map<String, Object>> rows;
        private FrozenJdbc(ReportRegistry.Definition definition, List<Map<String, Object>> rows) {
            this.definition = definition;
            this.rows = rows;
        }
        @Override public <T> T queryForObject(String sql, RowMapper<T> mapper, Object... args) {
            try {
                ResultSet rs = mock(ResultSet.class);
                if (sql.contains("JOIN report_job_dataset")) {
                    when(rs.getString(1)).thenReturn(reportType(definition.key()).name());
                    UUID requester = UUID.fromString("00000000-0000-0000-0000-000000000001");
                    when(rs.getObject(2, UUID.class)).thenReturn(requester);
                    Map<String, Object> manifest = new LinkedHashMap<>();
                    manifest.put("type", definition.key());
                    manifest.put("title", definition.label());
                    manifest.put("requesterId", requester.toString());
                    manifest.put("requesterName", "مدير الاختبار");
                    manifest.put("asOf", "2026-09-01T00:00:00Z");
                    manifest.put("dateBasis", definition.dateBases().keySet().iterator().next());
                    manifest.put("dateBasisLabel", "تاريخ الإنشاء");
                    manifest.put("filterDescription", Map.of("الفترة", "سبتمبر 2026"));
                    manifest.put("filters", Map.of("from", "2026-09-01"));
                    Map<String, Object> totals = new LinkedHashMap<>();
                    for (ReportRegistry.Field field : definition.summaries()) {
                        String key = field.key();
                        if (key.equals("orderCount") || key.equals("distinctTaskCount"))
                            totals.put(key, rows.size());
                        else if (rows.stream().anyMatch(row -> row.containsKey(key)
                                && row.get(key) instanceof Number)) totals.put(key, rows.size());
                        else if (rows.stream().anyMatch(row -> row.containsKey(key)
                                && row.get(key) instanceof String value
                                && value.matches("-?[0-9]+(?:\\.[0-9]+)?"))) {
                            BigDecimal sum = rows.stream().map(row ->
                                    new BigDecimal(row.get(key).toString()))
                                    .reduce(BigDecimal.ZERO, BigDecimal::add);
                            totals.put(key, sum.toPlainString());
                        } else totals.put(key, "0.00");
                    }
                    manifest.put("totals", totals);
                    manifest.put("totalElements", rows.size());
                    when(rs.getString(3)).thenReturn(json.writeValueAsString(manifest));
                    when(rs.getLong(4)).thenReturn((long) rows.size());
                    when(rs.getInt(5)).thenReturn((rows.size() + 99) / 100);
                } else {
                    int part = ((Number) args[1]).intValue();
                    List<Map<String, Object>> slice = rows.subList(part * 100,
                            Math.min(rows.size(), (part + 1) * 100));
                    when(rs.getInt(1)).thenReturn(slice.size());
                    when(rs.getString(2)).thenReturn(json.writeValueAsString(slice));
                }
                return mapper.mapRow(rs, 0);
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        }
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
            default -> throw new IllegalArgumentException(key);
        };
    }
}
