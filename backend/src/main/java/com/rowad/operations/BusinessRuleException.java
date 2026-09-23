package com.rowad.operations;

import org.springframework.http.HttpStatus;

/** Domain services will throw this for the documented 409/422 outcomes. */
public final class BusinessRuleException extends RuntimeException {
    private final String code;
    private final HttpStatus status;

    private BusinessRuleException(HttpStatus status, String code, String arabicMessage) {
        super(arabicMessage);
        this.status = status;
        this.code = code;
    }

    public static BusinessRuleException invalidInput(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.UNPROCESSABLE_CONTENT, code, arabicMessage);
    }

    public static BusinessRuleException conflict(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.CONFLICT, code, arabicMessage);
    }

    public static BusinessRuleException notFound(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.NOT_FOUND, code, arabicMessage);
    }

    public static BusinessRuleException throttled(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.TOO_MANY_REQUESTS, code, arabicMessage);
    }

    public static BusinessRuleException unavailable(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.SERVICE_UNAVAILABLE, code, arabicMessage);
    }

    public static BusinessRuleException unsupportedFormat(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, code, arabicMessage);
    }

    public static BusinessRuleException tooLarge(String code, String arabicMessage) {
        return new BusinessRuleException(HttpStatus.CONTENT_TOO_LARGE, code, arabicMessage);
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }
}
