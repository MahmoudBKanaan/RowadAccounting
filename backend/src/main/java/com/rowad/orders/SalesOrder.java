package com.rowad.orders;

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
@Table(name = "sales_order")
public class SalesOrder {
    @Id private UUID id;
    @Column(name = "number_value", nullable = false) private long numberValue;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(name = "invoice_id") private UUID invoiceId;
    @Column(name = "customer_name", length = 200) private String customerName;
    @Column(name = "customer_phone", length = 10) private String customerPhone;
    @Column(name = "buyer_vat_number", length = 30) private String buyerVatNumber;
    @Column(name = "buyer_address", length = 500) private String buyerAddress;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20) private OrderStatus status;
    @Enumerated(EnumType.STRING)
    @Column(name = "pricing_mode", nullable = false, length = 7) private PricingMode pricingMode;
    @Column(name = "discount_pct", nullable = false) private short discountPct;
    @Column(name = "total_before_discount", nullable = false, precision = 16, scale = 2)
    private BigDecimal totalBeforeDiscount;
    @Column(name = "discount_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal discountAmount;
    @Column(name = "net_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal netAmount;
    @Column(name = "vat_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal vatAmount;
    @Column(name = "gross_total", nullable = false, precision = 16, scale = 2)
    private BigDecimal grossTotal;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected SalesOrder() {}

    public UUID getId() { return id; }
    public UUID getCreatedBy() { return createdBy; }
    public long getNumberValue() { return numberValue; }
    public UUID getInvoiceId() { return invoiceId; }
    public OrderStatus getStatus() { return status; }
    public BigDecimal getGrossTotal() { return grossTotal; }
    public long getVersion() { return version; }
}
