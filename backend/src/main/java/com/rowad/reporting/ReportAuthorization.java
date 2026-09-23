package com.rowad.reporting;

import com.rowad.identity.AuthorizationPolicy;
import org.springframework.stereotype.Component;

/** The owner resolved KB instruction 00.02 in favor of delegated explicit report grants. */
@Component
public final class ReportAuthorization {
    private final AuthorizationPolicy policy;
    public ReportAuthorization(AuthorizationPolicy policy) { this.policy = policy; }
    public void requireRead() { policy.requireReportRead(policy.currentActor()); }
    public void requireExport() { policy.requireReportExport(policy.currentActor()); }
}
