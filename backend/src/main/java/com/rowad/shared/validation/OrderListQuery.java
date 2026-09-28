package com.rowad.shared.validation;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/** Typed order-list filters. Authorization scope must be added by the service. */
public record OrderListQuery(PageQuery page, String status, String customerPhone,
        Instant createdFrom, Instant createdTo, UUID creatorId, UUID itemId,
        String issueState) {
    private static final Set<String> ALLOWED = Set.of("page", "size", "sort", "search",
            "status", "customerPhone", "createdFrom", "createdTo", "creatorId",
            "itemId", "issueState");
    private static final Set<String> PAGE_KEYS = Set.of("page", "size", "sort", "search");
    private static final Set<String> STATUSES = Set.of("PENDING_PAYMENT", "PARTIALLY_PAID", "PAID", "REFUNDED");

    public static OrderListQuery parse(Map<String, String> raw) {
        for (String key : raw.keySet()) {
            if (!ALLOWED.contains(key)) {
                throw ApiInputException.malformed("UNKNOWN_FILTER", "معلمة البحث غير معروفة.");
            }
        }
        Map<String, String> pageInput = new java.util.LinkedHashMap<>();
        for (String key : PAGE_KEYS) {
            if (raw.containsKey(key)) pageInput.put(key, raw.get(key));
        }
        PageQuery page = PageQuery.parse(pageInput);
        String status = raw.get("status");
        if (status != null && !STATUSES.contains(status)) {
            throw ApiInputException.invalid("INVALID_STATUS_FILTER", "حالة الطلب المطلوبة غير صالحة.");
        }
        String phone = raw.get("customerPhone");
        if (!PhoneNormalizer.isValid(phone)) {
            throw ApiInputException.invalid("INVALID_PHONE_FILTER", "رقم الجوال للبحث غير صالح.");
        }
        phone = PhoneNormalizer.normalize(phone);
        Instant from = instant(raw.get("createdFrom"));
        Instant to = instant(raw.get("createdTo"));
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiInputException.invalid("INVALID_DATE_RANGE", "نهاية الفترة تسبق بدايتها.");
        }
        if (from != null && to != null && from.equals(to)) {
            throw ApiInputException.invalid("INVALID_DATE_RANGE", "الفترة المحددة فارغة.");
        }
        String issueState = raw.get("issueState");
        if (issueState != null && !Set.of("ISSUED", "UNISSUED").contains(issueState)) {
            throw ApiInputException.invalid("INVALID_ISSUE_FILTER", "حالة إصدار الفاتورة غير صالحة.");
        }
        return new OrderListQuery(page, status, phone, from, to,
                uuid(raw.get("creatorId")), uuid(raw.get("itemId")), issueState);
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
        catch (DateTimeParseException exception) {
            throw ApiInputException.malformed("MALFORMED_DATE", "صيغة التاريخ غير صالحة.");
        }
    }

    /** Pass this to NamedParameterJdbcTemplate, never interpolate values into SQL. */
    public MapSqlParameterSource bindings() {
        return new MapSqlParameterSource()
                .addValue("searchPattern", page.searchLikeParameter())
                .addValue("statusFilter", status)
                .addValue("phoneFilter", customerPhone)
                .addValue("createdFrom", createdFrom == null ? null : java.sql.Timestamp.from(createdFrom))
                .addValue("createdTo", createdTo == null ? null : java.sql.Timestamp.from(createdTo))
                .addValue("creatorFilter", creatorId)
                .addValue("itemFilter", itemId)
                .addValue("issueStateFilter", issueState)
                .addValue("searchPhonePattern", page.search() == null ? null :
                        "%" + PhoneNormalizer.normalize(page.search()).replace("\\", "\\\\")
                                .replace("%", "\\%").replace("_", "\\_") + "%")
                .addValue("limit", page.size())
                .addValue("offset", (long) page.page() * page.size());
    }
}
