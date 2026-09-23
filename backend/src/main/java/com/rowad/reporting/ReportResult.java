package com.rowad.reporting;

import java.util.List;
import java.util.Map;

/** Stable result contract for every family; detailed query implementations populate it. */
public record ReportResult(String type, String title, List<ReportRegistry.Field> columns,
        List<ReportRegistry.Field> summaries, List<Map<String, Object>> rows,
        Map<String, Object> totals, Map<String, String> filterDescription,
        String dateBasis, String dateBasisLabel, int page, int size, long totalElements) {
    public ReportResult {
        columns = List.copyOf(columns);
        summaries = List.copyOf(summaries);
        rows = List.copyOf(rows);
        totals = Map.copyOf(totals);
        filterDescription = Map.copyOf(filterDescription);
        if (page < 0 || size < 1 || size > 100 || totalElements < 0 || rows.size() > size) {
            throw new IllegalArgumentException("Invalid report pagination");
        }
    }
}
