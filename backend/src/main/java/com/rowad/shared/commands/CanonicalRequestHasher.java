package com.rowad.shared.commands;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Deterministic hash of a validated, normalized command payload (never raw JSON text). */
@Component
public final class CanonicalRequestHasher {
    private final ObjectMapper mapper;

    public CanonicalRequestHasher(ObjectMapper mapper) { this.mapper = mapper; }

    public String sha256(Map<String, ?> payload) {
        String canonical = canonicalJson(payload);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    public String canonicalJson(Map<String, ?> payload) {
        Objects.requireNonNull(payload, "payload");
        StringBuilder result = new StringBuilder();
        append(result, payload);
        return result.toString();
    }

    private void append(StringBuilder result, Object value) {
        if (value == null) {
            result.append("null");
        } else if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            map.forEach((key, item) -> {
                if (!(key instanceof String text) || text.isEmpty()) {
                    throw new IllegalArgumentException("Canonical request keys must be nonempty strings");
                }
                sorted.put(text, item);
            });
            result.append('{');
            boolean first = true;
            for (var entry : sorted.entrySet()) {
                if (!first) result.append(',');
                first = false;
                result.append(mapper.writeValueAsString(entry.getKey())).append(':');
                append(result, entry.getValue());
            }
            result.append('}');
        } else if (value instanceof List<?> list) {
            result.append('[');
            for (int index = 0; index < list.size(); index++) {
                if (index > 0) result.append(',');
                append(result, list.get(index));
            }
            result.append(']');
        } else if (value instanceof String || value instanceof UUID || value instanceof Instant
                || value instanceof Enum<?>) {
            result.append(mapper.writeValueAsString(value.toString()));
        } else if (value instanceof Boolean flag) {
            result.append(flag);
        } else if (value instanceof BigDecimal decimal) {
            result.append(decimal.stripTrailingZeros().toPlainString());
        } else if (value instanceof BigInteger || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            result.append(value);
        } else {
            throw new IllegalArgumentException("Unsupported canonical request value: "
                    + value.getClass().getName());
        }
    }
}
