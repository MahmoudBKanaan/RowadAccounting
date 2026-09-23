package com.rowad.shared.api;

import java.util.Map;

/** Public Arabic error shape. Never copy framework exception text into it. */
public record ApiError(String code, String message, Map<String, String> fieldErrors, String requestId) {
    public ApiError {
        fieldErrors = Map.copyOf(fieldErrors == null ? Map.of() : fieldErrors);
    }
}
