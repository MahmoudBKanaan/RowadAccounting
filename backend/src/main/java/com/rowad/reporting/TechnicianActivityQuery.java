package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.Period;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Technician workload uses saved workflow timestamps, never order money. */
@Service
public class TechnicianActivityQuery {
    private final TaskReportSource source;
    private final JdbcTemplate clock;

    public TechnicianActivityQuery(TaskReportSource source, JdbcTemplate clock) {
        this.source = source;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRED)
    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter,
            Period period) {
        if (!definition.key().equals("technician-activity")
                || period.family() != ReportType.TECHNICIAN_ACTIVITY)
            throw new IllegalArgumentException("Technician activity period required");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()",
                Timestamp.class).toInstant();
        Map<UUID, Work> groups = new LinkedHashMap<>();
        for (TaskReportSource.Task task : source.load(period, filter, false)) {
            if (task.technicianId() == null || task.startedAt() == null) continue;
            Work work = groups.computeIfAbsent(task.technicianId(), ignored ->
                    new Work(task.technicianId(), task.technician()));
            work.started++;
            work.queueWaits.add(TaskReportMetrics.seconds(task.createdAt(), task.startedAt()));
            switch (task.status()) {
                case "IN_PROGRESS" -> work.active++;
                case "COMPLETED" -> work.completed++;
                case "FAILED" -> work.failed++;
                default -> throw new IllegalStateException("Started task has unexpected state");
            }
            // Active tasks have no end, so they do not enter execution averages.
            if (task.endedAt() != null)
                work.execution.add(TaskReportMetrics.seconds(task.startedAt(), task.endedAt()));
        }
        List<Map<String, Object>> all = new ArrayList<>();
        long started = 0, completed = 0, failed = 0, active = 0;
        for (Work work : groups.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("technicianId", work.id.toString());
            row.put("technician", work.name);
            row.put("startedCount", work.started);
            row.put("completedCount", work.completed);
            row.put("failedCount", work.failed);
            row.put("activeCount", work.active);
            row.put("meanQueueWait", TaskReportMetrics.display(mean(work.queueWaits)));
            row.put("meanDuration", TaskReportMetrics.display(mean(work.execution)));
            row.put("medianDuration", TaskReportMetrics.display(median(work.execution)));
            all.add(row);
            started += work.started;
            completed += work.completed;
            failed += work.failed;
            active += work.active;
        }
        all.sort(Comparator.comparing((Map<String, Object> row) -> (String) row.get("technician"))
                .thenComparing(row -> (String) row.get("technicianId")));
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("startedCount", started);
        totals.put("completedCount", completed);
        totals.put("failedCount", failed);
        totals.put("activeCount", active);
        long offset = (long) filter.page() * filter.size();
        int first = (int) Math.min(all.size(), offset);
        List<Map<String, Object>> page = all.subList(first,
                (int) Math.min(all.size(), offset + filter.size()));
        Map<String, String> description = TaskReportMetrics.description(definition, filter, asOf);
        description.put("المدد", "بالثواني؛ زمن الانتظار من الإنشاء إلى البدء، والتنفيذ من البدء إلى النهاية. "
                + "المهام النشطة بلا مدة تنفيذ مكتملة.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), page, totals, description, filter.dateBasis(),
                definition.dateBases().get(filter.dateBasis()), filter.page(), filter.size(), all.size());
    }

    private static BigDecimal mean(List<BigDecimal> values) {
        if (values.isEmpty()) return null;
        BigDecimal sum = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(values.size()), 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal median(List<BigDecimal> values) {
        if (values.isEmpty()) return null;
        List<BigDecimal> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle)
                : sorted.get(middle - 1).add(sorted.get(middle))
                        .divide(BigDecimal.valueOf(2), 6, RoundingMode.HALF_UP);
    }

    private static final class Work {
        final UUID id;
        final String name;
        long started, completed, failed, active;
        final List<BigDecimal> queueWaits = new ArrayList<>();
        final List<BigDecimal> execution = new ArrayList<>();
        Work(UUID id, String name) { this.id = id; this.name = name; }
    }
}
