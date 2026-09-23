package com.rowad.orders;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** API representation of an existing, committed order number: a JSON string. */
public record OrderNumber(long value) {
    public OrderNumber {
        if (value < 0 || value > 99_999_999L) {
            throw new IllegalArgumentException("Order number is outside the approved eight-digit range");
        }
    }

    @JsonValue
    public String display() {
        return String.format(Locale.ROOT, "%08d", value);
    }
}
