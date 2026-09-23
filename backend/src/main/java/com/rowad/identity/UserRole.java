package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.UUID;

@Entity
@Table(name = "user_role")
public class UserRole {
    @Id private UUID id;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "role_id", nullable = false) private UUID roleId;
    @Version @Column(nullable = false) private long version;

    protected UserRole() {}

    public UUID getUserId() { return userId; }
    public UUID getRoleId() { return roleId; }
}
