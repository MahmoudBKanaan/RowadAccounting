package com.rowad.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "catalog_category")
public class CatalogCategory {
    @Id private UUID id;
    @Column(nullable = false, length = 64) private String code;
    @Column(name = "name_ar", nullable = false, length = 100) private String nameAr;
    @Column(nullable = false) private boolean active;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected CatalogCategory() {}

    public UUID getId() { return id; }
    public String getCode() { return code; }
    public String getNameAr() { return nameAr; }
}
