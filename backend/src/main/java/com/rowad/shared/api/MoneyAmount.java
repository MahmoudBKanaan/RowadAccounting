package com.rowad.shared.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.rowad.shared.validation.ApiInputException;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Exact two-decimal JSON string, without implicit rounding or binary float. */
public record MoneyAmount(BigDecimal value) {
    private static final Pattern FORMAT = Pattern.compile("-?(0|[1-9][0-9]*)\\.[0-9]{2}");

    public MoneyAmount {
        if (value == null || value.scale() != 2 || value.signum() < 0) {
            throw new IllegalArgumentException("Money needs exactly two decimal places");
        }
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static MoneyAmount fromJson(String text) {
        if (text == null || !FORMAT.matcher(text).matches()) {
            throw ApiInputException.invalid("INVALID_MONEY", "المبلغ يجب أن يتكون من رقم بمنزلتين عشريتين.");
        }
        BigDecimal value = new BigDecimal(text);
        if (value.signum() < 0) {
            throw ApiInputException.invalid("INVALID_MONEY", "المبلغ لا يمكن أن يكون سالباً.");
        }
        return new MoneyAmount(value);
    }

    @JsonValue
    public String asJson() {
        return value.toPlainString();
    }
}
