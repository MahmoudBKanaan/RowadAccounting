package com.rowad.catalog;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/** Fail closed until the owner settles 00.02 settings delegation. */
@Component
public class CompanySettingsAccess {
    public void requireManage() {
        throw new AccessDeniedException("إدارة إعدادات الشركة معطلة حتى اعتماد قاعدة الصلاحيات.");
    }
}
