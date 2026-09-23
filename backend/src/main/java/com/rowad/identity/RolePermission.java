package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.UUID;

@Entity
@Table(name = "role_permission")
public class RolePermission {
    @Id private UUID id;
    @Column(name = "role_id", nullable = false) private UUID roleId;
    @Column(name = "permission_key", nullable = false, length = 100) private String permissionKey;
    @Version @Column(nullable = false) private long version;

    protected RolePermission() {}

    public UUID getRoleId() { return roleId; }
    public String getPermissionKey() { return permissionKey; }
}
