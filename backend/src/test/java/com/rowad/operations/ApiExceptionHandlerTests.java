package com.rowad.operations;

import com.rowad.shared.api.ApiError;
import com.rowad.shared.api.ApiExceptionHandler;
import com.rowad.shared.validation.ApiInputException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.core.MethodParameter;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiExceptionHandlerTests {
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    private static void example(String title) {}

    @Test
    void domainValidationHasArabicMessageAnd422() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        ResponseEntity<ApiError> response = handler.business(
                BusinessRuleException.invalidInput("INVALID_QUANTITY", "الكمية غير صالحة"), request);
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, response.getStatusCode());
        assertEquals(new ApiError("INVALID_QUANTITY", "الكمية غير صالحة",
                java.util.Map.of(), response.getBody().requestId()), response.getBody());
    }

    @Test
    void domainConflictRemains409() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        ResponseEntity<ApiError> response = handler.business(
                BusinessRuleException.conflict("STALE_VERSION", "تم تعديل السجل مسبقاً"), request);
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(new ApiError("STALE_VERSION", "تم تعديل السجل مسبقاً",
                java.util.Map.of(), response.getBody().requestId()), response.getBody());
    }

    @Test
    void malformedFrameworkRequestIs400WithOpaqueId() {
        var response = handler.malformed(new HttpMessageNotReadableException("internal English text",
                        new MockHttpInputMessage(new byte[0])),
                new MockHttpServletRequest());
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MALFORMED_REQUEST", response.getBody().code());
        assertFalse(response.getBody().message().contains("English"));
        assertFalse(response.getBody().requestId().isBlank());
    }

    @Test
    void typedJsonSemanticErrorRemains422WhenWrappedByFramework() {
        var wrapped = new HttpMessageNotReadableException("parser detail",
                ApiInputException.invalid("INVALID_MONEY", "المبلغ غير صالح."),
                new MockHttpInputMessage(new byte[0]));
        var response = handler.malformed(wrapped, new MockHttpServletRequest());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, response.getStatusCode());
        assertEquals("INVALID_MONEY", response.getBody().code());
    }

    @Test
    void beanValidationIs422WithArabicFieldErrors() throws Exception {
        var binding = new BeanPropertyBindingResult(new Object(), "request");
        binding.addError(new FieldError("request", "title", "العنوان مطلوب."));
        var parameter = new MethodParameter(ApiExceptionHandlerTests.class
                .getDeclaredMethod("example", String.class), 0);
        var response = handler.fieldValidation(new MethodArgumentNotValidException(parameter, binding),
                new MockHttpServletRequest());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, response.getStatusCode());
        assertEquals("العنوان مطلوب.", response.getBody().fieldErrors().get("title"));
    }

    @Test
    void uploadAndMediaErrorsAre413And415() {
        var request = new MockHttpServletRequest();
        var oversized = handler.oversized(new MaxUploadSizeExceededException(20_000_000L), request);
        assertEquals(HttpStatus.CONTENT_TOO_LARGE, oversized.getStatusCode());
        assertTrue(oversized.getBody().message().contains("٢٠٬٠٠٠٬٠٠٠ بايت"));
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                handler.unsupported(new HttpMediaTypeNotSupportedException("text/plain"), request).getStatusCode());
    }

    @Test
    void documentedDomainOutcomesInclude404429And503() {
        var request = new MockHttpServletRequest();
        assertEquals(HttpStatus.NOT_FOUND,
                handler.business(BusinessRuleException.notFound("NOT_FOUND", "السجل غير متاح."),
                        request).getStatusCode());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS,
                handler.business(BusinessRuleException.throttled("RATE_LIMITED", "حاول لاحقاً."),
                        request).getStatusCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                handler.business(BusinessRuleException.unavailable("MAINTENANCE", "الخدمة متوقفة مؤقتاً."),
                        request).getStatusCode());
    }
}
