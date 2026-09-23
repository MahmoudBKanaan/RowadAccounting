package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "app_user")
public class AppUser {
    @Id private UUID id;
    @Column(nullable = false, length = 64) private String username;
    @Column(name = "normalized_username", nullable = false, length = 64) private String normalizedUsername;
    @Column(name = "display_name", nullable = false, length = 200) private String displayName;
    @Column(name = "password_hash", nullable = false, length = 255) private String passwordHash;
    @Column(nullable = false) private boolean active;
    @Column(name = "must_change_password", nullable = false) private boolean mustChangePassword;
    @Column(name = "temporary_credential_expires_at") private Instant temporaryCredentialExpiresAt;
    @Column(name = "auth_version", nullable = false) private long authVersion;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected AppUser() {}

    public UUID getId() { return id; }
    public String getNormalizedUsername() { return normalizedUsername; }
    public boolean isActive() { return active; }
    public long getAuthVersion() { return authVersion; }
    public boolean mustChangePassword() { return mustChangePassword; }
    public Instant getTemporaryCredentialExpiresAt() { return temporaryCredentialExpiresAt; }
}
