package com.rowad.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "catalog_item")
public class CatalogItem {
    @Id private UUID id;
    @Column(name = "name_ar", nullable = false, length = 200) private String nameAr;
    @Column(name = "category_id", nullable = false) private UUID categoryId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 7) private CatalogKind kind;
    @Column(nullable = false, length = 50) private String unit;
    @Column(name = "gross_price", precision = 16, scale = 2) private BigDecimal grossPrice;
    @Column(nullable = false) private boolean active;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected CatalogItem() {}

    public UUID getId() { return id; }
    public BigDecimal getGrossPrice() { return grossPrice; }
    public boolean isActive() { return active; }
}
