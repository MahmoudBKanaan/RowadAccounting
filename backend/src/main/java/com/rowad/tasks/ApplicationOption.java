package com.rowad.tasks;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "application_option")
public class ApplicationOption {
    @Id @Column(length = 32) private String code;
    @Column(name = "name_ar", nullable = false, length = 200) private String nameAr;
    @Column(nullable = false) private boolean active;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected ApplicationOption() {}

    public String getCode() { return code; }
    public String getNameAr() { return nameAr; }
}
