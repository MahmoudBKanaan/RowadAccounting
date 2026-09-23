package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.UUID;

@Entity
@Table(name = "permission")
public class Permission {
    @Id private UUID id;
    @Column(name = "permission_key", nullable = false, length = 100) private String permissionKey;
    @Column(name = "name_ar", nullable = false, length = 200) private String nameAr;
    @Column(name = "description_ar", nullable = false, length = 1000) private String descriptionAr;
    @Column(name = "protected_scope", nullable = false) private boolean protectedScope;
    @Version @Column(nullable = false) private long version;

    protected Permission() {}

    public String getPermissionKey() { return permissionKey; }
    public boolean isProtectedScope() { return protectedScope; }
}
