package com.rowad.shared.api;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;

public final class RequestIds {
    public static final String ATTRIBUTE = RequestIds.class.getName() + ".id";
    public static final String HEADER = "X-Request-Id";

    private RequestIds() {}

    public static String current(HttpServletRequest request) {
        Object existing = request.getAttribute(ATTRIBUTE);
        if (existing instanceof String id && !id.isBlank()) return id;
        String generated = UUID.randomUUID().toString();
        request.setAttribute(ATTRIBUTE, generated);
        return generated;
    }
}
