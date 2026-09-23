package com.rowad.shared.validation;

import java.util.regex.Pattern;

/** Strict required command headers; stale but valid versions remain 409 in services. */
public final class CommandHeaders {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern VERSION = Pattern.compile("\"(0|[1-9][0-9]{0,18})\"");

    private CommandHeaders() {}

    public static String idempotencyKey(String raw) {
        if (raw == null || !KEY.matcher(raw).matches()) {
            throw ApiInputException.malformed("MALFORMED_IDEMPOTENCY_KEY",
                    "مفتاح منع التكرار مطلوب أو صيغته غير صالحة.");
        }
        return raw;
    }

    public static long ifMatchVersion(String raw) {
        if (raw == null || !VERSION.matcher(raw).matches()) {
            throw ApiInputException.malformed("MALFORMED_IF_MATCH",
                    "ترويسة نسخة السجل مطلوبة أو صيغتها غير صالحة.");
        }
        try { return Long.parseLong(raw.substring(1, raw.length() - 1)); }
        catch (NumberFormatException ex) {
            throw ApiInputException.malformed("MALFORMED_IF_MATCH", "نسخة السجل غير صالحة.");
        }
    }
}
