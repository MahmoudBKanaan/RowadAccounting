package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.Period;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Task-only workflow summary; overlapping application groups are non-additive. */
@Service
public class TaskOverviewQuery {
    private final TaskReportSource source;
    private final JdbcTemplate clock;

    public TaskOverviewQuery(TaskReportSource source, JdbcTemplate clock) {
        this.source = source;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRED)
    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter,
            Period period) {
        if (!definition.key().equals("task-overview")
                || period.family() != ReportType.TASK_OVERVIEW)
            throw new IllegalArgumentException("Task overview period required");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()",
                Timestamp.class).toInstant();
        List<TaskReportSource.Task> tasks = source.load(period, filter, true);
        Map<String, Long> states = new LinkedHashMap<>();
        for (String state : List.of("CREATED", "IN_PROGRESS", "COMPLETED", "FAILED"))
            states.put(state, 0L);
        Map<UUID, Count> creators = new LinkedHashMap<>();
        Map<String, Count> options = new LinkedHashMap<>();
        Map<String, Count> reasons = new LinkedHashMap<>();
        List<Map<String, Object>> all = new ArrayList<>();
        for (TaskReportSource.Task task : tasks) {
            states.merge(task.status(), 1L, Long::sum);
            creators.computeIfAbsent(task.creatorId(), ignored ->
                    new Count(task.creatorId().toString(), task.creator())).count++;
            for (TaskReportSource.Option option : task.options())
                options.computeIfAbsent(option.code(), ignored ->
                        new Count(option.code(), option.label())).count++;
            if (task.failureReason() != null)
                reasons.computeIfAbsent(task.failureReason(), ignored ->
                        new Count(task.failureReason(), task.failureReason())).count++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", task.id().toString());
            row.put("taskNumber", task.number());
            row.put("status", task.status());
            row.put("creator", task.creator());
            row.put("technician", task.technician());
            row.put("option", task.options().stream().map(TaskReportSource.Option::label)
                    .reduce((left, right) -> left + "، " + right).orElse(null));
            row.put("failureReason", task.failureReason());
            row.put("createdAt", task.createdAt().toString());
            row.put("startedAt", text(task.startedAt()));
            row.put("endedAt", text(task.endedAt()));
            row.put("queueWaitSeconds", TaskReportMetrics.display(
                    TaskReportMetrics.seconds(task.createdAt(), task.startedAt())));
            row.put("executionSeconds", TaskReportMetrics.display(
                    TaskReportMetrics.seconds(task.startedAt(), task.endedAt())));
            all.add(row);
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("distinctTaskCount", tasks.size());
        totals.put("createdCount", states.get("CREATED"));
        totals.put("inProgressCount", states.get("IN_PROGRESS"));
        totals.put("completedCount", states.get("COMPLETED"));
        totals.put("failedCount", states.get("FAILED"));
        totals.put("byCreator", groups(creators.values()));
        totals.put("byOption", groups(options.values()));
        totals.put("failedReasons", groups(reasons.values()));
        totals.put("optionGroupsAdditive", false);
        long offset = (long) filter.page() * filter.size();
        int first = (int) Math.min(all.size(), offset);
        List<Map<String, Object>> page = all.subList(first,
                (int) Math.min(all.size(), offset + filter.size()));
        Map<String, String> description = TaskReportMetrics.description(definition, filter, asOf);
        description.put("مجموعات خيارات التطبيق",
                "غير قابلة للجمع؛ قد تظهر المهمة نفسها في أكثر من خيار.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), page, totals, description, filter.dateBasis(),
                definition.dateBases().get(filter.dateBasis()), filter.page(), filter.size(), all.size());
    }

    private static String text(Instant value) { return value == null ? null : value.toString(); }

    private static List<Map<String, Object>> groups(Iterable<Count> source) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Count group : source) result.add(Map.of("key", group.key,
                "label", group.label, "count", group.count));
        return result;
    }

    private static final class Count {
        final String key;
        final String label;
        long count;
        Count(String key, String label) { this.key = key; this.label = label; }
    }
}
