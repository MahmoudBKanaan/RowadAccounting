package com.rowad.catalog;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/** Fail closed until the owner settles the 00.02 catalog delegation rule. */
@Component
public class CatalogManageAccess {
    public void requireManage() {
        throw new AccessDeniedException("إدارة المنتجات والخدمات معطلة حتى اعتماد قاعدة الصلاحيات.");
    }
}
