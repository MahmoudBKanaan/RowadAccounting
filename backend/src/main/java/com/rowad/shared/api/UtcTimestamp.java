package com.rowad.shared.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.time.Instant;

/** API timestamps always serialize as UTC ISO-8601 with Z. */
public record UtcTimestamp(Instant value) {
    public UtcTimestamp {
        if (value == null) throw new IllegalArgumentException("Timestamp is required");
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static UtcTimestamp fromJson(String value) {
        return new UtcTimestamp(Instant.parse(value));
    }

    @JsonValue
    public String asJson() {
        return value.toString();
    }
}
