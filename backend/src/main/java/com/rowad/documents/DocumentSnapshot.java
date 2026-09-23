package com.rowad.documents;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Immutable issue-time content; renderer cache fields are deliberately absent. */
public record DocumentSnapshot(Map<String, Object> payload, String html,
        String templateVersion, UUID logoAssetId, Integer logoVersion) {
    public DocumentSnapshot {
        payload = freeze(Objects.requireNonNull(payload, "payload"));
        if (html == null || html.isBlank() || templateVersion == null
                || templateVersion.isBlank()) {
            throw new IllegalArgumentException("Document HTML and template version are required");
        }
        if ((logoAssetId == null) != (logoVersion == null)) {
            throw new IllegalArgumentException("Logo ID and version must be paired");
        }
    }

    private static Map<String, Object> freeze(Map<String, ?> input) {
        Map<String, Object> copy = new LinkedHashMap<>();
        input.forEach((key, value) -> copy.put(Objects.requireNonNull(key), freezeValue(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static Object freezeValue(Object value) {
        if (value == null || value instanceof String || value instanceof Number
                || value instanceof Boolean) return value;
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, nested) -> {
                if (!(key instanceof String text)) throw new IllegalArgumentException("Non-text snapshot key");
                copy.put(text, freezeValue(nested));
            });
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(freezeValue(item)));
            return Collections.unmodifiableList(copy);
        }
        throw new IllegalArgumentException("Unsupported mutable snapshot value: " + value.getClass());
    }
}
