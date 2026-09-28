package com.rowad.shared.api;

import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.logging.SafeFailureLogger;
import com.rowad.shared.validation.ApiInputException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.io.IOException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Consistent public outcomes for /api/v1 controllers; no raw Java/SQL messages. */
@RestControllerAdvice
public class ApiExceptionHandler {
    private final SafeFailureLogger failureLogger = new SafeFailureLogger();
    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message,
            Map<String, String> fields, HttpServletRequest request) {
        return ResponseEntity.status(status).body(
                new ApiError(code, message, fields, RequestIds.current(request)));
    }

    @ExceptionHandler(BusinessRuleException.class)
    public ResponseEntity<ApiError> business(BusinessRuleException ex, HttpServletRequest request) {
        return error(ex.status(), ex.code(), ex.getMessage(), Map.of(), request);
    }

    @ExceptionHandler(ApiInputException.class)
    public ResponseEntity<ApiError> input(ApiInputException ex, HttpServletRequest request) {
        return error(ex.status(), ex.code(), ex.getMessage(), Map.of(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> fieldValidation(MethodArgumentNotValidException ex,
            HttpServletRequest request) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError field : ex.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(field.getField(), arabicOrGeneric(field.getDefaultMessage()));
        }
        return error(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_FIELDS",
                "يرجى تصحيح الحقول المحددة.", fields, request);
    }

    @ExceptionHandler({HandlerMethodValidationException.class, ConstraintViolationException.class})
    public ResponseEntity<ApiError> methodValidation(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_FIELDS",
                "يرجى تصحيح الحقول المحددة.", Map.of(), request);
    }

    private static String arabicOrGeneric(String message) {
        return message != null && message.codePoints().anyMatch(c -> c >= 0x0600 && c <= 0x06ff)
                ? message : "القيمة غير صالحة.";
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestPartException.class, MultipartException.class})
    public ResponseEntity<ApiError> malformed(Exception ex, HttpServletRequest request) {
        Throwable cause = ex;
        while (cause != null) {
            if (cause instanceof ApiInputException input) return input(input, request);
            if (ex instanceof MultipartException && cause instanceof IOException) {
                return error(HttpStatus.SERVICE_UNAVAILABLE, "UPLOAD_STORAGE_UNAVAILABLE",
                        "تعذر حفظ الملف المؤقت أو اكتمال نقله. حاول مرة أخرى.", Map.of(), request);
            }
            cause = cause.getCause();
        }
        return error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                "تعذر قراءة الطلب. تحقق من نوع البيانات والمعلمات المطلوبة.", Map.of(), request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> oversized(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE",
                "حجم الملف يتجاوز ٢٠ ميجابايت (٢٠٬٠٠٠٬٠٠٠ بايت).", Map.of(), request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> unsupported(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FORMAT",
                "نوع الملف أو المحتوى غير مدعوم.", Map.of(), request);
    }

    @ExceptionHandler({DataIntegrityViolationException.class, OptimisticLockingFailureException.class})
    public ResponseEntity<ApiError> integrity(Exception ex, HttpServletRequest request) {
        failureLogger.record(request, "CONFLICT", HttpStatus.CONFLICT.value(), ex);
        return error(HttpStatus.CONFLICT, "CONFLICT", "تعذر إتمام العملية بسبب تعارض في البيانات.",
                Map.of(), request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> missing(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "لم يتم العثور على المورد المطلوب.",
                Map.of(), request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> method(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "طريقة الطلب غير مدعومة.",
                Map.of(), request);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiError> unauthenticated(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "يرجى تسجيل الدخول.",
                Map.of(), request);
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiError> badCredentials(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS",
                "اسم المستخدم أو كلمة المرور غير صحيحة.", Map.of(), request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiError> forbidden(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, "FORBIDDEN", "ليست لديك صلاحية لهذه العملية.",
                Map.of(), request);
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void disconnected() {
        // MVC already owns completion after an SSE client disconnects. The
        // response is committed, so there is no JSON error body to write.
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> unexpected(Exception ex, HttpServletRequest request) {
        failureLogger.record(request, "INTERNAL_ERROR", HttpStatus.INTERNAL_SERVER_ERROR.value(), ex);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "حدث خطأ غير متوقع. حاول مرة أخرى أو تواصل مع المسؤول.", Map.of(), request);
    }
}
