package com.rowad.reporting;

import com.rowad.shared.validation.ApiInputException;
import com.rowad.shared.validation.PhoneNormalizer;
import com.rowad.shared.validation.SafeText;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One validated report query contract. Repositories bind values and choose SQL from fixed report keys. */
public record ReportFilter(String dateBasis, LocalDate from, LocalDate to,
        Map<String, String> values, int page, int size) {
    private static final Set<String> CONTROL = Set.of("dateBasis", "from", "to", "page", "size");
    private static final Set<String> UUID_FIELDS = Set.of("creatorId", "itemId", "categoryId",
            "actorId", "orderId", "technicianId");
    private static final Set<String> ORDER_STATUSES = Set.of("PENDING_PAYMENT", "PARTIALLY_PAID", "PAID", "REFUNDED");
    private static final Set<String> TASK_STATUSES = Set.of("CREATED", "IN_PROGRESS", "COMPLETED", "FAILED");
    private static final Set<String> OPTIONS = Set.of("CLEAR_ACRYLIC", "METAL_BOARD",
            "CUSTOMER_WALL", "VINYL_BOARD", "FOREX", "WHITE_ACRYLIC", "BLACK_ACRYLIC");

    public ReportFilter { values = Map.copyOf(values); }

    public static ReportFilter parse(ReportRegistry.Definition definition, Map<String, String> raw) {
        for (String key : raw.keySet()) {
            if (!CONTROL.contains(key) && !definition.filters().containsKey(key)) {
                throw ApiInputException.malformed("UNKNOWN_REPORT_FILTER", "معلمة التقرير غير معروفة.");
            }
        }
        if (definition.key().equals("internal-vat") && !raw.containsKey("dateBasis")) {
            throw ApiInputException.invalid("DATE_BASIS_REQUIRED",
                    "اختر أساس تاريخ صريحاً لملخص الضريبة الداخلي.");
        }
        String basis = raw.getOrDefault("dateBasis", switch (definition.key()) {
            case "payment-refund-activity" -> "event";
            case "technician-activity" -> "start";
            default -> "creation";
        });
        if (!definition.dateBases().containsKey(basis)) {
            throw ApiInputException.invalid("INVALID_DATE_BASIS", "أساس التاريخ غير مسموح لهذا التقرير.");
        }
        LocalDate from = date(raw.get("from"));
        LocalDate to = date(raw.get("to"));
        if (from != null && to != null && to.isBefore(from)) {
            throw ApiInputException.invalid("INVALID_DATE_RANGE", "نهاية الفترة تسبق بدايتها.");
        }
        int page = number(raw.getOrDefault("page", "0"), "page");
        int size = number(raw.getOrDefault("size", "25"), "size");
        if (size < 1 || size > 100) {
            throw ApiInputException.invalid("INVALID_PAGE", "حجم الصفحة خارج النطاق المسموح.");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : definition.filters().keySet()) {
            String value = raw.get(key);
            if (value == null) continue;
            value = value.trim();
            if (value.isEmpty() || value.codePointCount(0, value.length()) > 200
                    || !SafeText.isSafe(value)) {
                throw ApiInputException.invalid("INVALID_REPORT_FILTER", "قيمة عامل التصفية غير صالحة.");
            }
            if (UUID_FIELDS.contains(key)) {
                if (!value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
                    throw ApiInputException.malformed("MALFORMED_UUID", "معرّف عامل التصفية غير صالح.");
                }
                try { value = UUID.fromString(value).toString(); }
                catch (IllegalArgumentException ex) {
                    throw ApiInputException.malformed("MALFORMED_UUID", "معرّف عامل التصفية غير صالح.");
                }
            } else if (key.equals("status")) {
                Set<String> allowed = definition.key().equals("task-overview")
                        ? TASK_STATUSES : ORDER_STATUSES;
                if (!allowed.contains(value)) throw ApiInputException.invalid(
                        "INVALID_REPORT_STATUS", "حالة التقرير غير صالحة.");
            } else if (key.equals("issueState") && !Set.of("ISSUED", "UNISSUED").contains(value)) {
                throw ApiInputException.invalid("INVALID_ISSUE_FILTER", "حالة إصدار الفاتورة غير صالحة.");
            } else if (key.equals("eventType") && !Set.of("PAYMENT", "REFUND").contains(value)) {
                throw ApiInputException.invalid("INVALID_EVENT_TYPE", "نوع الحركة غير صالح.");
            } else if (key.equals("outcome") && !Set.of("COMPLETED", "FAILED").contains(value)) {
                throw ApiInputException.invalid("INVALID_OUTCOME", "نتيجة المهمة غير صالحة.");
            } else if (key.equals("option") && !OPTIONS.contains(value)) {
                throw ApiInputException.invalid("INVALID_OPTION", "خيار التطبيق غير صالح.");
            } else if (key.equals("customerPhone")) {
                if (!PhoneNormalizer.isValid(value)) throw ApiInputException.invalid(
                        "INVALID_PHONE_FILTER", "رقم الجوال للبحث غير صالح.");
                value = PhoneNormalizer.normalize(value);
            } else if (key.equals("number")) {
                value = PhoneNormalizer.normalize(value);
                if (!value.matches("[0-9]{8}")) throw ApiInputException.invalid(
                        "INVALID_ORDER_NUMBER", "رقم الطلب غير صالح.");
            }
            values.put(key, value);
        }
        return new ReportFilter(basis, from, to, values, page, size);
    }

    private static LocalDate date(String raw) {
        if (raw == null) return null;
        try {
            if (!raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new DateTimeParseException("", raw, 0);
            return LocalDate.parse(raw);
        } catch (DateTimeParseException ex) {
            throw ApiInputException.malformed("MALFORMED_DATE", "صيغة التاريخ غير صالحة.");
        }
    }

    private static int number(String raw, String field) {
        if (raw == null || !raw.matches("[0-9]{1,9}")) throw ApiInputException.malformed(
                "MALFORMED_PAGE", "قيمة " + (field.equals("page") ? "الصفحة" : "حجم الصفحة") + " غير صالحة.");
        try { return Integer.parseInt(raw); }
        catch (NumberFormatException ex) {
            throw ApiInputException.malformed("MALFORMED_PAGE", "قيمة الصفحة غير صالحة.");
        }
    }
}
