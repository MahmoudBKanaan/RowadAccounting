package com.rowad.shared.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = SaudiMobileValidator.class)
public @interface SaudiMobile {
    String message() default "رقم الجوال يجب أن يبدأ بـ 05 ويتكون من عشرة أرقام.";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}
