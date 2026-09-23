package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import org.springframework.security.access.AccessDeniedException;

/** One source for frontend action hints and transactional command guards. */
public record PolicyDecision(String name, boolean permitted, String reason, Denial denial) {
    public enum Denial { NONE, FORBIDDEN, CONFLICT }

    public static PolicyDecision allowed(String name) {
        return new PolicyDecision(name, true, null, Denial.NONE);
    }

    public static PolicyDecision forbidden(String name, String reason) {
        return new PolicyDecision(name, false, reason, Denial.FORBIDDEN);
    }

    public static PolicyDecision conflict(String name, String reason) {
        return new PolicyDecision(name, false, reason, Denial.CONFLICT);
    }

    public void enforce() {
        if (permitted) return;
        if (denial == Denial.FORBIDDEN) throw new AccessDeniedException(reason);
        throw BusinessRuleException.conflict("ACTION_UNAVAILABLE", reason);
    }
}
