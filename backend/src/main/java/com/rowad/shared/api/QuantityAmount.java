package com.rowad.shared.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.rowad.shared.validation.ApiInputException;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Exact three-decimal JSON string for billable quantity. */
public record QuantityAmount(BigDecimal value) {
    private static final Pattern FORMAT = Pattern.compile("(0|[1-9][0-9]*)\\.[0-9]{3}");

    public QuantityAmount {
        if (value == null || value.scale() != 3 || value.signum() <= 0
                || value.compareTo(new BigDecimal("100000.000")) > 0) {
            throw new IllegalArgumentException("Quantity needs exactly three decimal places");
        }
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static QuantityAmount fromJson(String text) {
        if (text == null || !FORMAT.matcher(text).matches()) {
            throw ApiInputException.invalid("INVALID_QUANTITY", "الكمية يجب أن تتكون من رقم بثلاث منازل عشرية.");
        }
        BigDecimal value = new BigDecimal(text);
        if (value.signum() <= 0 || value.compareTo(new BigDecimal("100000.000")) > 0) {
            throw ApiInputException.invalid("INVALID_QUANTITY", "الكمية خارج النطاق المسموح.");
        }
        return new QuantityAmount(value);
    }

    @JsonValue
    public String asJson() {
        return value.toPlainString();
    }
}
