package com.rowad.shared.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public final class SaudiMobileValidator implements ConstraintValidator<SaudiMobile, String> {
    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return PhoneNormalizer.isValid(value);
    }
}
