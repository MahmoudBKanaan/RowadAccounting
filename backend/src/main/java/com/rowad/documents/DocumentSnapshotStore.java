package com.rowad.documents;

import java.time.Instant;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

/** Internal insert-only persistence; issue/payment services must own authorization and locks. */
@Repository
public class DocumentSnapshotStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    DocumentSnapshotStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    void insertInvoice(UUID id, UUID orderId, long numberValue, UUID issuerId,
            Instant issuedAt, DocumentSnapshot snapshot) {
        requireTransaction();
        requireIdentity(snapshot, "INVOICE", "I-" + String.format(Locale.ROOT, "%08d", numberValue),
                orderId, issuerId, issuedAt);
        jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                + "snapshot_json,snapshot_html,template_version,logo_asset_id,logo_version) "
                + "VALUES (?,?,?,?,?,CAST(? AS jsonb),?,?,?,?)",
                id, orderId, numberValue, issuerId, java.sql.Timestamp.from(issuedAt),
                json.writeValueAsString(snapshot.payload()), snapshot.html(),
                snapshot.templateVersion(), snapshot.logoAssetId(), snapshot.logoVersion());
    }

    public void insertReceipt(UUID id, UUID paymentId, UUID orderId, UUID invoiceIdAtPayment,
            long numberValue, UUID cashierId, Instant paidAt, DocumentSnapshot snapshot) {
        requireTransaction();
        requireIdentity(snapshot, "RECEIPT", "R-" + String.format(Locale.ROOT, "%08d", numberValue),
                orderId, cashierId, paidAt);
        if (!Objects.equals(snapshot.payload().get("paymentId"), paymentId.toString())
                || !Objects.equals(snapshot.payload().get("invoiceIdAtPayment"),
                    invoiceIdAtPayment == null ? null : invoiceIdAtPayment.toString())) {
            throw new IllegalArgumentException("Receipt payment/invoice snapshot mismatch");
        }
        jdbc.update("INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,"
                + "issued_by,issued_at,snapshot_json,snapshot_html,template_version,"
                + "logo_asset_id,logo_version) VALUES (?,?,?,?,?,?,?,CAST(? AS jsonb),?,?,?,?)",
                id, paymentId, orderId, invoiceIdAtPayment, numberValue, cashierId,
                java.sql.Timestamp.from(paidAt), json.writeValueAsString(snapshot.payload()),
                snapshot.html(), snapshot.templateVersion(), snapshot.logoAssetId(),
                snapshot.logoVersion());
    }

    DocumentSnapshot loadInvoice(UUID id) { return load("invoice", id); }
    DocumentSnapshot loadReceipt(UUID id) { return load("receipt", id); }

    private DocumentSnapshot load(String table, UUID id) {
        // Table names are internal fixed literals, never request input. Caller must authorize first.
        if (!List.of("invoice", "receipt").contains(table)) throw new IllegalArgumentException();
        List<DocumentSnapshot> rows = jdbc.query("SELECT snapshot_json::text,snapshot_html,"
                + "template_version,logo_asset_id,logo_version FROM " + table + " WHERE id=?",
                (rs, ignored) -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> payload = json.readValue(rs.getString(1), Map.class);
                    int logoVersion = rs.getInt(5);
                    return new DocumentSnapshot(payload, rs.getString(2), rs.getString(3),
                            rs.getObject(4, UUID.class), rs.wasNull() ? null : logoVersion);
                }, id);
        if (rows.size() != 1) throw new IllegalArgumentException("Document not found");
        return rows.getFirst();
    }

    private static void requireIdentity(DocumentSnapshot snapshot, String type, String number,
            UUID orderId, UUID actorId, Instant time) {
        Objects.requireNonNull(snapshot);
        Map<?, ?> order = (Map<?, ?>) snapshot.payload().get("order");
        if (!type.equals(snapshot.payload().get("documentType"))
                || !number.equals(snapshot.payload().get("number"))
                || !orderId.toString().equals(order.get("id"))
                || !actorId.toString().equals(snapshot.payload().get("issuedBy"))
                || !time.toString().equals(snapshot.payload().get("issuedAt"))) {
            throw new IllegalArgumentException("Document snapshot identity mismatch");
        }
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Document snapshot insert requires a business transaction");
        }
    }
}
