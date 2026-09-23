package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.UUID;

@Entity
@Table(name = "app_role")
public class AppRole {
    @Id private UUID id;
    @Column(nullable = false, length = 64) private String code;
    @Column(name = "name_ar", nullable = false, length = 200) private String nameAr;
    @Column(name = "description_ar", nullable = false, length = 1000) private String descriptionAr;
    @Column(name = "protected", nullable = false) private boolean protectedRole;
    @Version @Column(nullable = false) private long version;

    protected AppRole() {}

    public UUID getId() { return id; }
    public String getCode() { return code; }
    public boolean isProtectedRole() { return protectedRole; }
}
