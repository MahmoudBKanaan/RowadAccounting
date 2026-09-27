package com.rowad.catalog;

import com.rowad.identity.AuthorizationPolicy;
import org.springframework.stereotype.Component;

/** Company settings and logo access follow the current account's explicit grant. */
@Component
public class CompanySettingsAccess {
    private final AuthorizationPolicy authorization;

    public CompanySettingsAccess(AuthorizationPolicy authorization) {
        this.authorization = authorization;
    }

    public void requireManage() {
        authorization.requireGrant(authorization.currentActor(), "settings.manage");
    }
}
