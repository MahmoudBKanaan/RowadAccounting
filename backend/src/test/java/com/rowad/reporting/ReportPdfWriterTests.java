package com.rowad.reporting;

import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.documents.render.TrustedSnapshotHtmlPolicy;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ReportPdfWriterTests {
    private static final UUID JOB = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final byte[] PDF = "%PDF-1.7\nmock-part\n".getBytes(StandardCharsets.US_ASCII);
    private final ObjectMapper json = JsonMapper.builder().build();
    private final ReportRegistry registry = new ReportRegistry();
    @TempDir Path directory;

    @Test
    void allEightArabicLayoutsIncludeSavedMetadataAndValidateAsOfflineHtml() throws Exception {
        for (ReportRegistry.Definition definition : registry.all()) {
            List<String> html = new ArrayList<>();
            LocalPdfRenderer renderer = fakeRenderer(html);
            FakeJdbc spool = new FakeJdbc(definition, List.of());
            Path path = directory.resolve(definition.key() + ".pdf");
            ReportPdfWriter.Result result = new ReportPdfWriter(spool, json, registry, renderer)
                    .write(JOB, path);
            assertEquals("application/pdf", result.mediaType());
            assertEquals(1, result.partCount());
            assertEquals(0, result.rowCount());
            assertArrayEquals(PDF, Files.readAllBytes(path));
            String page = html.getFirst();
            assertTrue(page.contains(definition.label()));
            assertTrue(page.contains("مدير الاختبار"));
            assertTrue(page.contains("أساس التاريخ"));
            assertTrue(page.contains("عوامل التصفية النشطة"));
            assertTrue(page.contains("إجماليات التقرير الكامل"));
            assertTrue(page.contains("عدد السجلات"));
            for (ReportRegistry.Field column : definition.columns())
                assertTrue(page.contains(column.label()));
        }
    }

    @Test
    void twoThousandAndOneRowsAreInTwoNumberedPdfsWithExactIdsAndReconciledSums()
            throws Exception {
        ReportRegistry.Definition definition = registry.require("order-register");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 1; i <= 2_001; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "order-id-" + i);
            row.put("number", String.format("%08d", i));
            row.put("customer", "عميل " + i);
            row.put("status", "PAID");
            row.put("gross", "115.00");
            row.put("net", "100.00");
            row.put("vat", "15.00");
            row.put("discount", "0.00");
            row.put("createdAt", "2026-09-01T00:00:00Z");
            rows.add(row);
        }
        List<String> html = new ArrayList<>();
        ReportPdfWriter.Result result = new ReportPdfWriter(new FakeJdbc(definition, rows),
                json, registry, fakeRenderer(html)).write(JOB, directory.resolve("all.zip"));
        assertEquals("application/zip", result.mediaType());
        assertEquals(2, result.partCount());
        assertEquals(2_001, result.rowCount());
        assertEquals(2, html.size());
        assertTrue(html.getFirst().contains("مدفوع"));
        assertFalse(html.getFirst().contains(">PAID<"));
        assertEquals(2_000, occurrences(html.get(0), "<tr><td class=\"sequence\">"));
        assertEquals(1, occurrences(html.get(1), "<tr><td class=\"sequence\">"));
        Set<String> ids = new HashSet<>();
        for (String page : html) {
            for (int i = 1; i <= 2_001; i++)
                if (page.contains("order-id-" + i + "</small>")) ids.add("order-id-" + i);
        }
        assertEquals(2_001, ids.size());
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(Files.readAllBytes(result.file())), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
                entries.put(entry.getName(), zip.readAllBytes());
        }
        assertEquals(Set.of("part-001.pdf", "part-002.pdf", "manifest.json"), entries.keySet());
        Map<?, ?> manifest = json.readValue(entries.get("manifest.json"), Map.class);
        assertEquals(2_001, ((Number) manifest.get("rowCount")).intValue());
        assertEquals(2, ((Number) manifest.get("pdfPartCount")).intValue());
        List<?> parts = (List<?>) manifest.get("parts");
        assertEquals(2_000, ((Number) ((Map<?, ?>) parts.get(0)).get("rowCount")).intValue());
        assertEquals(1, ((Number) ((Map<?, ?>) parts.get(1)).get("rowCount")).intValue());
        assertEquals("230115.00", ((Map<?, ?>) manifest.get("additiveRowTotals")).get("gross"));
        assertEquals("230000.00", ((Map<?, ?>) ((Map<?, ?>) parts.get(0))
                .get("additiveRowTotals")).get("gross"));
        assertEquals("115.00", ((Map<?, ?>) ((Map<?, ?>) parts.get(1))
                .get("additiveRowTotals")).get("gross"));
    }

    @Test
    void missingChunkLeavesNoPublishedArtifact() {
        ReportRegistry.Definition definition = registry.require("order-register");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 101; i++) rows.add(Map.of("id", "id-" + i));
        FakeJdbc broken = new FakeJdbc(definition, rows);
        broken.missingPart = 1;
        Path output = directory.resolve("incomplete.pdf");
        assertThrows(RuntimeException.class, () -> new ReportPdfWriter(broken, json, registry,
                fakeRenderer(new ArrayList<>())).write(JOB, output));
        assertFalse(Files.exists(output));
    }

    @Test
    void longButValidRowsSplitBelowTwoThousandWithoutDroppingAnyId() throws Exception {
        ReportRegistry.Definition definition = registry.require("order-register");
        String longCustomer = "ن".repeat(3_000);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 1; i <= 2_000; i++) rows.add(Map.of(
                "id", "long-id-" + i, "number", String.format("%08d", i),
                "customer", longCustomer, "gross", "1.00", "net", "1.00",
                "vat", "0.00", "discount", "0.00"));
        List<String> html = new ArrayList<>();
        ReportPdfWriter.Result result = new ReportPdfWriter(new FakeJdbc(definition, rows),
                json, registry, fakeRenderer(html)).write(JOB, directory.resolve("long.zip"));
        assertEquals("application/zip", result.mediaType());
        assertTrue(result.partCount() > 1);
        assertEquals(2_000, result.rowCount());
        assertEquals(result.partCount(), html.size());
        for (String page : html)
            assertTrue(page.getBytes(StandardCharsets.UTF_8).length
                    <= TrustedSnapshotHtmlPolicy.MAX_HTML_BYTES);
        assertTrue(html.getFirst().contains("long-id-1</small>"));
        assertTrue(html.getLast().contains("long-id-2000</small>"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ROWAD_RENDERER_JAR", matches = ".+")
    void realChromiumRendersSearchableArabicSample() throws Exception {
        ReportRegistry.Definition definition = registry.require("order-register");
        List<Map<String, Object>> sample = new ArrayList<>();
        for (int i = 1; i <= 80; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "order-id-" + i);
            row.put("number", String.format("%08d", i));
            row.put("creator", "مدير الاختبار");
            row.put("customer", "شركة الأفق للتصميم " + i);
            row.put("status", "PAID");
            row.put("issued", true);
            row.put("gross", "115.00");
            row.put("net", "100.00");
            row.put("vat", "15.00");
            row.put("discount", "0.00");
            row.put("createdAt", "2026-09-01T00:00:00Z");
            sample.add(row);
        }
        Path destination = System.getenv("ROWAD_REPORT_SAMPLE_OUTPUT") == null
                ? directory.resolve("arabic-sample.pdf")
                : Path.of(System.getenv("ROWAD_REPORT_SAMPLE_OUTPUT"));
        try (LocalPdfRenderer real = new LocalPdfRenderer(System.getenv("ROWAD_RENDERER_JAR"))) {
            ReportPdfWriter.Result result = new ReportPdfWriter(
                    new FakeJdbc(definition, sample), json, registry, real)
                    .write(JOB, destination);
            assertEquals("application/pdf", result.mediaType());
            assertTrue(result.byteSize() > 1_000);
            assertEquals(80, result.rowCount());
        }
    }

    private LocalPdfRenderer fakeRenderer(List<String> captured) {
        LocalPdfRenderer renderer = mock(LocalPdfRenderer.class);
        when(renderer.renderReportHtml(anyString())).thenAnswer(call -> {
            String html = call.getArgument(0);
            TrustedSnapshotHtmlPolicy.validateHtml(html);
            captured.add(html);
            return PDF;
        });
        return renderer;
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = 0; (at = source.indexOf(needle, at)) >= 0; at += needle.length()) count++;
        return count;
    }

    private final class FakeJdbc extends JdbcTemplate {
        private final ReportRegistry.Definition definition;
        private final List<Map<String, Object>> rows;
        private int missingPart = -1;

        private FakeJdbc(ReportRegistry.Definition definition, List<Map<String, Object>> rows) {
            this.definition = definition;
            this.rows = rows;
        }

        @Override
        public <T> T queryForObject(String sql, RowMapper<T> mapper, Object... args) {
            try {
                ResultSet rs = mock(ResultSet.class);
                if (sql.contains("JOIN report_job_dataset")) {
                    when(rs.getString(1)).thenReturn(toEnum(definition.key()).name());
                    when(rs.getObject(2, UUID.class)).thenReturn(USER);
                    Map<String, Object> manifest = new LinkedHashMap<>();
                    manifest.put("type", definition.key());
                    manifest.put("title", definition.label());
                    manifest.put("requesterId", USER.toString());
                    manifest.put("requesterName", "مدير الاختبار");
                    manifest.put("asOf", "2026-09-01T00:00:00Z");
                    manifest.put("dateBasis", definition.dateBases().keySet().iterator().next());
                    manifest.put("dateBasisLabel", "تاريخ الإنشاء");
                    manifest.put("filterDescription", Map.of("الحالة", "جميع الحالات"));
                    manifest.put("filters", Map.of("from", "2026-09-01", "to", "2026-09-30"));
                    manifest.put("totals", Map.of("orderCount", rows.size(),
                            "gross", new java.math.BigDecimal("115.00").multiply(
                                    java.math.BigDecimal.valueOf(rows.size())).toPlainString()));
                    manifest.put("totalElements", rows.size());
                    when(rs.getString(3)).thenReturn(json.writeValueAsString(manifest));
                    when(rs.getLong(4)).thenReturn((long) rows.size());
                    when(rs.getInt(5)).thenReturn((rows.size() + 99) / 100);
                } else {
                    int part = ((Number) args[1]).intValue();
                    if (part == missingPart) throw new IllegalStateException("Missing spool part");
                    List<Map<String, Object>> slice = rows.subList(part * 100,
                            Math.min(rows.size(), (part + 1) * 100));
                    when(rs.getInt(1)).thenReturn(slice.size());
                    when(rs.getString(2)).thenReturn(json.writeValueAsString(slice));
                }
                return mapper.mapRow(rs, 0);
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        }
    }

    private static ReportType toEnum(String key) {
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
