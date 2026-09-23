package com.rowad.documents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "receipt")
public class Receipt {
    @Id private UUID id;
    @Column(name = "payment_id", nullable = false) private UUID paymentId;
    @Column(name = "order_id", nullable = false) private UUID orderId;
    @Column(name = "invoice_id") private UUID invoiceId;
    @Column(name = "number_value", nullable = false) private long numberValue;
    @Column(nullable = false, length = 10, insertable = false, updatable = false)
    private String number;
    @Column(name = "issued_by", nullable = false) private UUID issuedBy;
    @Column(name = "issued_at", nullable = false) private Instant issuedAt;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "snapshot_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> snapshotJson;
    @Column(name = "snapshot_html", nullable = false, columnDefinition = "text")
    private String snapshotHtml;
    @Column(name = "template_version", nullable = false, length = 64)
    private String templateVersion;
    @Column(name = "logo_asset_id") private UUID logoAssetId;
    @Column(name = "logo_version") private Integer logoVersion;
    @Column(name = "pdf_bytes", columnDefinition = "bytea") private byte[] pdfBytes;
    @Column(name = "pdf_sha256", length = 64) private String pdfSha256;
    @Enumerated(EnumType.STRING)
    @Column(name = "render_state", nullable = false, length = 10)
    private DocumentRenderState renderState;
    @Column(name = "render_error_code", length = 100) private String renderErrorCode;
    @Column(name = "render_attempts", nullable = false) private int renderAttempts;
    @Column(name = "rendered_at") private Instant renderedAt;

    protected Receipt() {}

    public UUID getId() { return id; }
    public UUID getPaymentId() { return paymentId; }
    public String getNumber() { return number; }
    public DocumentRenderState getRenderState() { return renderState; }
}
