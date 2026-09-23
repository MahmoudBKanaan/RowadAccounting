package com.rowad.shared.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public final class AllowedDiscountValidator implements ConstraintValidator<AllowedDiscount, Integer> {
    @Override
    public boolean isValid(Integer value, ConstraintValidatorContext context) {
        return value == null || value == 0 || value == 5 || value == 10 || value == 20;
    }
}
