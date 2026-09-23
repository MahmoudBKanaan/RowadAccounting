package com.rowad.payments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "order_payment")
public class OrderPayment {
    @Id private UUID id;
    @Column(name = "order_id", nullable = false) private UUID orderId;
    @Column(name = "confirmed_by", nullable = false) private UUID confirmedBy;
    @Column(name = "paid_at", nullable = false) private Instant paidAt;
    @Column(name = "net_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal netAmount;
    @Column(name = "vat_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal vatAmount;
    @Column(name = "gross_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal grossAmount;

    protected OrderPayment() {}

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public BigDecimal getGrossAmount() { return grossAmount; }
}
