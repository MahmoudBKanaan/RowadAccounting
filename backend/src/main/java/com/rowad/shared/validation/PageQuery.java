package com.rowad.shared.validation;

import java.util.Map;
import java.util.Set;

/** Parses list controls before any repository code; never accepts a SQL identifier. */
public record PageQuery(int page, int size, SortField sortField, Direction direction, String search) {
    private static final Set<String> ALLOWED = Set.of("page", "size", "sort", "search");

    public enum SortField {
        CREATED_AT("created_at"), NUMBER("number_value"), STATUS("status");
        private final String sqlColumn;
        SortField(String sqlColumn) { this.sqlColumn = sqlColumn; }
        public String sqlColumn() { return sqlColumn; }
    }

    public enum Direction { ASC, DESC }

    public static PageQuery parse(Map<String, String> raw) {
        for (String key : raw.keySet()) {
            if (!ALLOWED.contains(key)) {
                throw ApiInputException.malformed("UNKNOWN_FILTER", "معلمة البحث غير معروفة.");
            }
        }
        int page = parseInt(raw.getOrDefault("page", "0"), "page");
        int size = parseInt(raw.getOrDefault("size", "25"), "size");
        if (page < 0 || size < 1 || size > 100) {
            throw ApiInputException.invalid("INVALID_PAGE", "رقم الصفحة أو حجمها خارج النطاق المسموح.");
        }
        String sort = raw.getOrDefault("sort", "createdAt:desc");
        if (sort == null) throw ApiInputException.malformed("MALFORMED_SORT", "صيغة ترتيب النتائج غير صالحة.");
        String[] parts = sort.split(":", -1);
        if (parts.length != 2) {
            throw ApiInputException.malformed("MALFORMED_SORT", "صيغة ترتيب النتائج غير صالحة.");
        }
        SortField field = switch (parts[0]) {
            case "createdAt" -> SortField.CREATED_AT;
            case "number" -> SortField.NUMBER;
            case "status" -> SortField.STATUS;
            default -> throw ApiInputException.invalid("UNSUPPORTED_SORT", "حقل ترتيب النتائج غير مسموح.");
        };
        Direction direction = switch (parts[1].toLowerCase(java.util.Locale.ROOT)) {
            case "asc" -> Direction.ASC;
            case "desc" -> Direction.DESC;
            default -> throw ApiInputException.invalid("UNSUPPORTED_SORT", "اتجاه ترتيب النتائج غير مسموح.");
        };
        String search = raw.get("search");
        if (search != null) {
            search = search.trim();
            if (search.codePointCount(0, search.length()) > 200) {
                throw ApiInputException.invalid("SEARCH_TOO_LONG", "نص البحث طويل جداً.");
            }
            if (!SafeText.isSafe(search)) {
                throw ApiInputException.invalid("INVALID_SEARCH", "نص البحث يحتوي على محارف غير مسموحة.");
            }
            if (search.isEmpty()) search = null;
        }
        return new PageQuery(page, size, field, direction, search);
    }

    private static int parseInt(String value, String field) {
        if (value == null || !value.matches("[0-9]{1,9}")) {
            throw ApiInputException.malformed("MALFORMED_QUERY", "قيمة معلمة " + field + " غير صالحة.");
        }
        try { return Integer.parseInt(value); }
        catch (NumberFormatException ex) {
            throw ApiInputException.malformed("MALFORMED_QUERY", "قيمة معلمة " + field + " غير صالحة.");
        }
    }

    /** Only enum-owned column strings appear here; caller must still add scope predicates. */
    public String orderBySql() {
        return sortField.sqlColumn() + " " + direction.name() + ", id " + direction.name();
    }

    /** Use only as a bound parameter to LIKE ... ESCAPE '\\'. */
    public String searchLikeParameter() {
        if (search == null) return null;
        return "%" + search.replace("\\", "\\\\").replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }
}
