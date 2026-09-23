package com.rowad.shared.logging;

import com.rowad.shared.api.RequestIds;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.HandlerMapping;

/** Logs diagnostic identifiers only; never exception messages, URLs or input. */
public final class SafeFailureLogger {
    private static final Logger LOG = LoggerFactory.getLogger(SafeFailureLogger.class);

    public void record(HttpServletRequest request, String code, int status, Exception failure) {
        Object matched = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String route = matched instanceof String pattern
                && pattern.matches("/[A-Za-z0-9_/{}/.:-]{1,160}") ? pattern : "unmatched";
        String method = request.getMethod();
        if (method == null || !method.matches("[A-Z]{1,10}")) method = "UNKNOWN";
        String exception = failure.getClass().getSimpleName();
        Throwable root = failure;
        for (int depth = 0; depth < 8 && root.getCause() != null
                && root.getCause() != root; depth++) root = root.getCause();
        String rootException = root.getClass().getSimpleName();
        String appFrame = "none";
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().startsWith("com.rowad.")
                    && frame.getClassName().matches("[A-Za-z0-9_.$]+")
                    && frame.getMethodName().matches("[A-Za-z0-9_$<>]+")) {
                appFrame = frame.getClassName() + "." + frame.getMethodName()
                        + ":" + Math.max(0, frame.getLineNumber());
                break;
            }
        }
        String sqlState = "none";
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.matches("[A-Z0-9]{5}")) sqlState = state;
                break;
            }
        }
        // No exception object is passed to SLF4J: its message/stack can
        // contain SQL values, request text, tokens or customer details.
        LOG.warn("event=api_failure requestId={} status={} code={} method={} route={} "
                        + "exception={} rootException={} appFrame={} sqlState={}",
                RequestIds.current(request), status, code, method, route,
                exception, rootException, appFrame, sqlState);
    }
}
