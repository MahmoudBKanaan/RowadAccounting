package com.rowad.reporting;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

final class TaskReportMetrics {
    private TaskReportMetrics() {}

    static BigDecimal seconds(Instant first, Instant last) {
        return first == null || last == null ? null
                : BigDecimal.valueOf(Duration.between(first, last).toNanos(), 9);
    }

    static String display(BigDecimal seconds) {
        return seconds == null ? null : seconds.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static Map<String, String> description(ReportRegistry.Definition definition,
            ReportFilter filter, Instant asOf) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put("أساس التاريخ", definition.dateBases().get(filter.dateBasis()));
        if (filter.from() != null) details.put("من تاريخ", filter.from().toString());
        if (filter.to() != null) details.put("إلى تاريخ", filter.to().toString());
        filter.values().forEach((key, value) ->
                details.put(definition.filters().get(key), value));
        details.put("البيانات حتى", asOf.toString());
        return details;
    }
}
