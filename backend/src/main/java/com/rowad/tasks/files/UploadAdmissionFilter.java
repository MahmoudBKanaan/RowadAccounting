package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.StorageCapacityService;
import com.rowad.shared.api.ApiSecurityErrors;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/** Holds one of two global slots through multipart parsing and the upload handler. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public final class UploadAdmissionFilter extends OncePerRequestFilter {
    private final UploadPolicy policy;
    private final StorageCapacityService capacity;
    private final ObjectMapper mapper;

    public UploadAdmissionFilter(UploadPolicy policy, StorageCapacityService capacity,
            ObjectMapper mapper) {
        this.policy = policy;
        this.capacity = capacity;
        this.mapper = mapper;
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod())
                || !"/api/v1/uploads".equals(request.getServletPath());
    }

    @Override protected void doFilterInternal(HttpServletRequest request,
            HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        // Unknown length (chunked transfer) is checked by the multipart parser.
        if (request.getContentLengthLong() >= 0) {
            try {
                policy.requireRequestSize(request.getContentLengthLong());
            } catch (BusinessRuleException ex) {
                ApiSecurityErrors.write(request, response, mapper, ex.status().value(),
                        ex.code(), ex.getMessage());
                return;
            }
        }
        UploadPolicy.Lease lease;
        try {
            capacity.requireNewUpload();
            lease = policy.beginStream();
        } catch (BusinessRuleException ex) {
            ApiSecurityErrors.write(request, response, mapper, ex.status().value(),
                    ex.code(), ex.getMessage());
            return;
        }
        try (lease) {
            chain.doFilter(request, response);
        }
    }
}
