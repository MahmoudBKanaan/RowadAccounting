package com.rowad.shared.api;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;

/** Security filters execute before MVC advice, so they use the same DTO here. */
public final class ApiSecurityErrors {
    private ApiSecurityErrors() {}

    public static void write(HttpServletRequest request, HttpServletResponse response,
            ObjectMapper mapper, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader(RequestIds.HEADER, RequestIds.current(request));
        mapper.writeValue(response.getOutputStream(),
                new ApiError(code, message, Map.of(), RequestIds.current(request)));
    }
}
