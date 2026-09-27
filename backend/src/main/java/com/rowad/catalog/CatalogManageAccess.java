package com.rowad.catalog;

import com.rowad.identity.AuthorizationPolicy;
import org.springframework.stereotype.Component;

/** Catalog commands require the current account's explicit management grant. */
@Component
public class CatalogManageAccess {
    private final AuthorizationPolicy authorization;

    public CatalogManageAccess(AuthorizationPolicy authorization) {
        this.authorization = authorization;
    }

    public void requireManage() {
        authorization.requireGrant(authorization.currentActor(), "catalog.manage");
    }
}
