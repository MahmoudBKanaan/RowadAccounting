package com.rowad.orders;

import com.rowad.catalog.CatalogKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "order_line")
public class OrderLine {
    @Id private UUID id;
    @Column(name = "order_id", nullable = false) private UUID orderId;
    @Column(nullable = false) private short position;
    @Column(name = "catalog_item_id", nullable = false) private UUID catalogItemId;
    @Column(name = "category_id", nullable = false) private UUID categoryId;
    @Column(name = "category_code_snapshot", nullable = false, length = 64)
    private String categoryCodeSnapshot;
    @Column(name = "category_name_snapshot", nullable = false, length = 100)
    private String categoryNameSnapshot;
    @Enumerated(EnumType.STRING)
    @Column(name = "kind_snapshot", nullable = false, length = 7) private CatalogKind kindSnapshot;
    @Column(name = "name_snapshot", nullable = false, length = 200) private String nameSnapshot;
    @Column(name = "unit_snapshot", nullable = false, length = 50) private String unitSnapshot;
    @Column(name = "catalog_price_gross_snapshot", nullable = false, precision = 16, scale = 2)
    private BigDecimal catalogPriceGrossSnapshot;
    @Column(name = "catalog_version_snapshot") private Long catalogVersionSnapshot;
    @Column(name = "applied_unit_price_gross", nullable = false, precision = 16, scale = 2)
    private BigDecimal appliedUnitPriceGross;
    @Column(nullable = false, precision = 12, scale = 3) private BigDecimal quantity;
    @Column(length = 500) private String note;
    @Column(name = "vat_rate_pct", nullable = false) private short vatRatePct;
    @Column(name = "gross_before_discount", nullable = false, precision = 16, scale = 2)
    private BigDecimal grossBeforeDiscount;
    @Column(name = "discount_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal discountAmount;
    @Column(name = "net_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal netAmount;
    @Column(name = "vat_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal vatAmount;
    @Column(name = "gross_after_discount", nullable = false, precision = 16, scale = 2)
    private BigDecimal grossAfterDiscount;
    @Version @Column(nullable = false) private long version;

    protected OrderLine() {}

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public String getNameSnapshot() { return nameSnapshot; }
    public Long getCatalogVersionSnapshot() { return catalogVersionSnapshot; }
    public BigDecimal getGrossAfterDiscount() { return grossAfterDiscount; }
}
