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
@Table(name = "order_refund")
public class OrderRefund {
    @Id private UUID id;
    @Column(name = "order_id", nullable = false) private UUID orderId;
    @Column(name = "payment_id", nullable = false) private UUID paymentId;
    @Column(name = "confirmed_by", nullable = false) private UUID confirmedBy;
    @Column(name = "refunded_at", nullable = false) private Instant refundedAt;
    @Column(name = "net_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal netAmount;
    @Column(name = "vat_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal vatAmount;
    @Column(name = "gross_amount", nullable = false, precision = 16, scale = 2)
    private BigDecimal grossAmount;
    @Column(length = 1000) private String note;

    protected OrderRefund() {}

    public UUID getId() { return id; }
    public UUID getPaymentId() { return paymentId; }
    public BigDecimal getGrossAmount() { return grossAmount; }
}
