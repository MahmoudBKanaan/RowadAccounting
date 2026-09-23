package com.rowad.shared.validation;

import org.springframework.http.HttpStatus;

/** Stable public outcome for a typed query/header parser. */
public final class ApiInputException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private ApiInputException(HttpStatus status, String code, String arabicMessage) {
        super(arabicMessage);
        this.status = status;
        this.code = code;
    }

    public static ApiInputException malformed(String code, String message) {
        return new ApiInputException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static ApiInputException invalid(String code, String message) {
        return new ApiInputException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
}
