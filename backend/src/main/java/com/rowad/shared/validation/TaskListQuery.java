package com.rowad.shared.validation;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/** Strict task-list controls; values are bound and never become SQL identifiers. */
public record TaskListQuery(PageQuery page, String status, UUID creatorId,
        UUID technicianId, Instant createdFrom, Instant createdTo,
        List<String> optionCodes, boolean myInProgress, boolean deadlinePriority) {
    private static final Set<String> ALLOWED = Set.of("page", "size", "sort", "search",
            "status", "creatorId", "technicianId", "createdFrom", "createdTo",
            "optionCodes", "myInProgress", "deadlinePriority");
    private static final Set<String> PAGE_KEYS = Set.of("page", "size", "sort", "search");
    private static final Set<String> STATUSES = Set.of(
            "CREATED", "IN_PROGRESS", "COMPLETED", "FAILED", "NOT_COMPLETED");

    public TaskListQuery {
        optionCodes = List.copyOf(optionCodes);
    }

    public static TaskListQuery parse(Map<String, String> raw) {
        for (String key : raw.keySet()) {
            if (!ALLOWED.contains(key)) {
                throw ApiInputException.malformed("UNKNOWN_FILTER", "معلمة البحث غير معروفة.");
            }
        }
        Map<String, String> pageInput = new LinkedHashMap<>();
        for (String key : PAGE_KEYS) {
            if (raw.containsKey(key)) pageInput.put(key, raw.get(key));
        }
        PageQuery page = PageQuery.parse(pageInput);
        String status = raw.get("status");
        if (status != null && !STATUSES.contains(status)) {
            throw ApiInputException.invalid("INVALID_STATUS_FILTER", "حالة المهمة المطلوبة غير صالحة.");
        }
        Instant from = instant(raw.get("createdFrom"));
        Instant to = instant(raw.get("createdTo"));
        if (from != null && to != null && !from.isBefore(to)) {
            throw ApiInputException.invalid("INVALID_DATE_RANGE", "الفترة المحددة فارغة أو معكوسة.");
        }
        String personal = raw.get("myInProgress");
        if (personal != null && !personal.equals("true") && !personal.equals("false")) {
            throw ApiInputException.invalid("INVALID_PERSONAL_FILTER", "مرشح مهامي قيد التنفيذ غير صالح.");
        }
        String priority = raw.get("deadlinePriority");
        if (priority != null && !priority.equals("true") && !priority.equals("false")) {
            throw ApiInputException.invalid("INVALID_DEADLINE_PRIORITY",
                    "ترتيب مهلة التسليم غير صالح.");
        }
        return new TaskListQuery(page, status, uuid(raw.get("creatorId")),
                uuid(raw.get("technicianId")), from, to, codes(raw.get("optionCodes")),
                "true".equals(personal), "true".equals(priority));
    }

    private static UUID uuid(String raw) {
        if (raw == null) return null;
        if (!raw.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
                + "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw ApiInputException.malformed("MALFORMED_UUID", "معرّف عامل التصفية غير صالح.");
        }
        try { return UUID.fromString(raw); }
        catch (IllegalArgumentException invalid) {
            throw ApiInputException.malformed("MALFORMED_UUID", "معرّف عامل التصفية غير صالح.");
        }
    }

    private static Instant instant(String raw) {
        if (raw == null) return null;
        try { return Instant.parse(raw); }
        catch (DateTimeParseException invalid) {
            throw ApiInputException.malformed("MALFORMED_DATE", "صيغة التاريخ غير صالحة.");
        }
    }

    private static List<String> codes(String raw) {
        if (raw == null) return List.of();
        List<String> codes = Arrays.asList(raw.split(",", -1));
        if (codes.isEmpty() || codes.size() > 20 || codes.stream().anyMatch(
                code -> !code.matches("[A-Z][A-Z0-9_]{0,31}"))
                || Set.copyOf(codes).size() != codes.size()) {
            throw ApiInputException.invalid("INVALID_OPTION_FILTER", "مرشح خيارات التطبيق غير صالح.");
        }
        return List.copyOf(codes);
    }

    public MapSqlParameterSource bindings(UUID actorId) {
        return new MapSqlParameterSource("actorId", actorId)
                .addValue("statusFilter", status)
                .addValue("creatorFilter", creatorId)
                .addValue("technicianFilter", technicianId)
                .addValue("createdFrom", createdFrom == null ? null : Timestamp.from(createdFrom))
                .addValue("createdTo", createdTo == null ? null : Timestamp.from(createdTo))
                .addValue("optionCodes", optionCodes)
                .addValue("searchPattern", page.searchLikeParameter())
                .addValue("limit", page.size())
                .addValue("offset", (long) page.page() * page.size());
    }
}
