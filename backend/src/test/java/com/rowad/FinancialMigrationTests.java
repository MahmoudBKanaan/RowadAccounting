package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class FinancialMigrationTests {
    private static final String PRINTING_CATEGORY = "00000000-0000-4000-8000-000000000001";

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate runtime;

    private Connection transaction() throws SQLException {
        Connection connection = DriverManager.getConnection(
                System.getenv("ROWAD_DB_URL"), System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
        connection.setAutoCommit(false);
        return connection;
    }

    private record Fixture(UUID orderId, UUID creatorId, UUID cashierId, UUID managerId) {}
    private record Payment(UUID paymentId, UUID receiptId) {}

    private void insertUser(Statement sql, UUID id, String displayName) throws SQLException {
        String username = "test" + id.toString().replace("-", "");
        sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                + "VALUES ('" + id + "', '" + username + "', '" + username + "', '"
                + displayName + "', 'test-only-hash')");
    }

    private Fixture insertOrder(Statement sql) throws SQLException {
        UUID creatorId = UUID.randomUUID();
        UUID cashierId = UUID.randomUUID();
        UUID managerId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        insertUser(sql, creatorId, "موظف تجريبي");
        insertUser(sql, cashierId, "محاسب تجريبي");
        insertUser(sql, managerId, "مدير تجريبي");
        sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active) "
                + "VALUES ('" + itemId + "', 'لوحة تجريبية', '" + PRINTING_CATEGORY
                + "', 'PRODUCT', 'قطعة', 115.00, true)");
        sql.executeUpdate("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, gross_total) "
                + "VALUES ('" + orderId + "', nextval('order_number_seq'), '" + creatorId
                + "', 'CATALOG', 0, 115.00, 0.00, 100.00, 15.00, 115.00)");
        sql.executeUpdate("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, unit_snapshot, "
                + "catalog_price_gross_snapshot, applied_unit_price_gross, quantity, vat_rate_pct, "
                + "gross_before_discount, discount_amount, net_amount, vat_amount, gross_after_discount) "
                + "VALUES ('" + UUID.randomUUID() + "', '" + orderId + "', 1, '" + itemId + "', '"
                + PRINTING_CATEGORY + "', 'PRINTING', 'الطباعة', 'PRODUCT', 'لوحة تجريبية', 'قطعة', "
                + "115.00, 115.00, 1.000, 15, 115.00, 0.00, 100.00, 15.00, 115.00)");
        return new Fixture(orderId, creatorId, cashierId, managerId);
    }

    private UUID issueInvoice(Statement sql, Fixture fixture) throws SQLException {
        UUID invoiceId = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO invoice (id, order_id, number_value, issued_by, issued_at, "
                + "snapshot_json, snapshot_html, template_version) VALUES ('" + invoiceId + "', '"
                + fixture.orderId() + "', nextval('invoice_number_seq'), '" + fixture.creatorId()
                + "', CURRENT_TIMESTAMP, '{\"title\":\"فاتورة\"}'::jsonb, '<p>فاتورة</p>', 'v1')");
        sql.executeUpdate("UPDATE sales_order SET invoice_id = '" + invoiceId
                + "', version = version + 1 WHERE id = '" + fixture.orderId() + "'");
        return invoiceId;
    }

    private Payment pay(Statement sql, Fixture fixture, UUID invoiceAtReceiptCreation) throws SQLException {
        UUID paymentId = UUID.randomUUID();
        UUID receiptId = UUID.randomUUID();
        String invoiceSql = invoiceAtReceiptCreation == null ? "NULL" : "'" + invoiceAtReceiptCreation + "'";
        sql.executeUpdate("INSERT INTO order_payment (id, order_id, confirmed_by, paid_at, "
                + "net_amount, vat_amount, gross_amount) VALUES ('" + paymentId + "', '"
                + fixture.orderId() + "', '" + fixture.cashierId() + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)");
        sql.executeUpdate("INSERT INTO receipt (id, payment_id, order_id, invoice_id, number_value, "
                + "issued_by, issued_at, snapshot_json, snapshot_html, template_version) VALUES ('"
                + receiptId + "', '" + paymentId + "', '" + fixture.orderId() + "', "
                + invoiceSql + ", nextval('receipt_number_seq'), '" + fixture.cashierId()
                + "', CURRENT_TIMESTAMP, '{\"title\":\"سند قبض\"}'::jsonb, '<p>سند قبض</p>', 'v1')");
        sql.executeUpdate("UPDATE sales_order SET status = 'PAID', version = version + 1 WHERE id = '"
                + fixture.orderId() + "'");
        return new Payment(paymentId, receiptId);
    }

    private UUID refund(Statement sql, Fixture fixture, Payment payment) throws SQLException {
        UUID refundId = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO order_refund (id, order_id, payment_id, confirmed_by, refunded_at, "
                + "net_amount, vat_amount, gross_amount, note) VALUES ('" + refundId + "', '"
                + fixture.orderId() + "', '" + payment.paymentId() + "', '" + fixture.managerId()
                + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00, 'ملاحظة تجريبية')");
        sql.executeUpdate("UPDATE sales_order SET status = 'REFUNDED', version = version + 1 WHERE id = '"
                + fixture.orderId() + "'");
        return refundId;
    }

    private void expectSqlState(Connection connection, Statement sql, String command, String expectedState)
            throws SQLException {
        Savepoint savepoint = connection.setSavepoint();
        SQLException failure = assertThrows(SQLException.class, () -> sql.executeUpdate(command));
        assertEquals(expectedState, failure.getSQLState());
        connection.rollback(savepoint);
    }

    @Test
    void fullInvoicePaymentReceiptAndRefundKeepActorsAndSnapshots() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            UUID invoiceId = issueInvoice(sql, fixture);
            Payment payment = pay(sql, fixture, invoiceId);
            UUID refundId = refund(sql, fixture, payment);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            try (ResultSet row = sql.executeQuery("SELECT i.number, i.issued_by, i.snapshot_json ->> 'title', "
                    + "r.number, r.issued_by, r.invoice_id, p.gross_amount, f.gross_amount, o.status "
                    + "FROM sales_order o JOIN invoice i ON i.id = o.invoice_id "
                    + "JOIN order_payment p ON p.order_id = o.id JOIN receipt r ON r.payment_id = p.id "
                    + "JOIN order_refund f ON f.payment_id = p.id WHERE o.id = '" + fixture.orderId() + "'")) {
                assertTrue(row.next());
                assertTrue(row.getString(1).matches("I-[0-9]{8}"));
                assertEquals(fixture.creatorId(), row.getObject(2, UUID.class));
                assertEquals("فاتورة", row.getString(3));
                assertTrue(row.getString(4).matches("R-[0-9]{8}"));
                assertEquals(fixture.cashierId(), row.getObject(5, UUID.class));
                assertEquals(invoiceId, row.getObject(6, UUID.class));
                assertEquals("115.00", row.getBigDecimal(7).toPlainString());
                assertEquals("115.00", row.getBigDecimal(8).toPlainString());
                assertEquals("REFUNDED", row.getString(9));
                assertFalse(row.next());
            }
            assertEquals(fixture.managerId(), queryUuid(sql,
                    "SELECT confirmed_by FROM order_refund WHERE id = '" + refundId + "'"));
            connection.rollback();
        }
    }

    @Test
    void receiptCreatedBeforeInvoiceKeepsNullInvoiceReference() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            Payment payment = pay(sql, fixture, null);
            UUID laterInvoiceId = issueInvoice(sql, fixture);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            try (ResultSet row = sql.executeQuery("SELECT invoice_id FROM receipt WHERE id = '"
                    + payment.receiptId() + "'")) {
                assertTrue(row.next());
                assertNull(row.getObject(1));
            }
            assertEquals(laterInvoiceId, queryUuid(sql,
                    "SELECT invoice_id FROM sales_order WHERE id = '" + fixture.orderId() + "'"));
            connection.rollback();
        }
    }

    @Test
    void oneBusinessActionCannotCreateDuplicateDocumentsOrEvents() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            UUID invoiceId = issueInvoice(sql, fixture);
            Payment payment = pay(sql, fixture, invoiceId);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            expectSqlState(connection, sql, "INSERT INTO invoice (id, order_id, number_value, issued_by, "
                    + "issued_at, snapshot_json, snapshot_html, template_version) VALUES ('"
                    + UUID.randomUUID() + "', '" + fixture.orderId() + "', nextval('invoice_number_seq'), '"
                    + fixture.creatorId() + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>نسخة</p>', 'v1')", "23505");
            expectSqlState(connection, sql, "INSERT INTO order_payment (id, order_id, confirmed_by, paid_at, "
                    + "net_amount, vat_amount, gross_amount) VALUES ('" + UUID.randomUUID() + "', '"
                    + fixture.orderId() + "', '" + fixture.cashierId()
                    + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)", "23514");
            expectSqlState(connection, sql, "INSERT INTO receipt (id, payment_id, order_id, invoice_id, "
                    + "number_value, issued_by, issued_at, snapshot_json, snapshot_html, template_version) "
                    + "VALUES ('" + UUID.randomUUID() + "', '" + payment.paymentId() + "', '"
                    + fixture.orderId() + "', '" + invoiceId + "', nextval('receipt_number_seq'), '"
                    + fixture.cashierId() + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>نسخة</p>', 'v1')", "23505");
            sql.execute("SET CONSTRAINTS ALL DEFERRED");
            refund(sql, fixture, payment);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            expectSqlState(connection, sql, "INSERT INTO order_refund (id, order_id, payment_id, confirmed_by, "
                    + "refunded_at, net_amount, vat_amount, gross_amount) VALUES ('"
                    + UUID.randomUUID() + "', '" + fixture.orderId() + "', '" + payment.paymentId()
                    + "', '" + fixture.managerId() + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)", "23505");
            connection.rollback();
        }
    }

    @Test
    void invoiceAndReceiptNumbersCannotBeReusedAcrossOrders() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture first = insertOrder(sql);
            UUID firstInvoice = issueInvoice(sql, first);
            Payment firstPayment = pay(sql, first, firstInvoice);
            Fixture second = insertOrder(sql);
            String invoiceNumber = queryNumberValue(sql, "invoice", firstInvoice);
            expectSqlState(connection, sql, "INSERT INTO invoice (id, order_id, number_value, issued_by, "
                    + "issued_at, snapshot_json, snapshot_html, template_version) VALUES ('"
                    + UUID.randomUUID() + "', '" + second.orderId() + "', " + invoiceNumber + ", '"
                    + second.creatorId() + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>فاتورة</p>', 'v1')",
                    "23505");
            UUID secondPayment = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO order_payment (id, order_id, confirmed_by, paid_at, "
                    + "net_amount, vat_amount, gross_amount) VALUES ('" + secondPayment + "', '"
                    + second.orderId() + "', '" + second.cashierId()
                    + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)");
            String receiptNumber = queryNumberValue(sql, "receipt", firstPayment.receiptId());
            expectSqlState(connection, sql, "INSERT INTO receipt (id, payment_id, order_id, "
                    + "number_value, issued_by, issued_at, snapshot_json, snapshot_html, template_version) "
                    + "VALUES ('" + UUID.randomUUID() + "', '" + secondPayment + "', '" + second.orderId()
                    + "', " + receiptNumber + ", '" + second.cashierId()
                    + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>سند قبض</p>', 'v1')", "23505");
            connection.rollback();
        }
    }

    @Test
    void financialStateAndFullAmountMustReconcileAtTransactionEnd() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            sql.executeUpdate("UPDATE sales_order SET status = 'PAID' WHERE id = '" + fixture.orderId() + "'");
            assertThrows(SQLException.class, () -> sql.execute("SET CONSTRAINTS ALL IMMEDIATE"));
            connection.rollback();
        }
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            Payment payment = pay(sql, fixture, null);
            sql.executeUpdate("INSERT INTO order_refund (id, order_id, payment_id, confirmed_by, refunded_at, "
                    + "net_amount, vat_amount, gross_amount) VALUES ('" + UUID.randomUUID() + "', '"
                    + fixture.orderId() + "', '" + payment.paymentId() + "', '" + fixture.managerId()
                    + "', CURRENT_TIMESTAMP, 99.00, 15.00, 114.00)");
            sql.executeUpdate("UPDATE sales_order SET status = 'REFUNDED' WHERE id = '" + fixture.orderId() + "'");
            assertThrows(SQLException.class, () -> sql.execute("SET CONSTRAINTS ALL IMMEDIATE"));
            connection.rollback();
        }
    }

    @Test
    void issuedSnapshotsAndFinancialEventsCannotBeChangedButPdfCacheCan() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            UUID invoiceId = issueInvoice(sql, fixture);
            Payment payment = pay(sql, fixture, invoiceId);
            UUID refundId = refund(sql, fixture, payment);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            expectSqlState(connection, sql, "UPDATE invoice SET snapshot_html = '<p>بديل</p>' WHERE id = '"
                    + invoiceId + "'", "23514");
            expectSqlState(connection, sql, "UPDATE receipt SET snapshot_json = '{}'::jsonb WHERE id = '"
                    + payment.receiptId() + "'", "23514");
            expectSqlState(connection, sql, "UPDATE order_payment SET gross_amount = 116.00 WHERE id = '"
                    + payment.paymentId() + "'", "23514");
            expectSqlState(connection, sql, "DELETE FROM order_refund WHERE id = '" + refundId + "'", "23514");
            sql.executeUpdate("UPDATE invoice SET render_state = 'READY', pdf_bytes = decode('25504446', 'hex'), "
                    + "pdf_sha256 = encode(sha256(decode('25504446', 'hex')), 'hex'), "
                    + "rendered_at = CURRENT_TIMESTAMP, render_attempts = 1 WHERE id = '" + invoiceId + "'");
            sql.executeUpdate("UPDATE receipt SET render_state = 'READY', pdf_bytes = decode('25504446', 'hex'), "
                    + "pdf_sha256 = encode(sha256(decode('25504446', 'hex')), 'hex'), "
                    + "rendered_at = CURRENT_TIMESTAMP, render_attempts = 1 WHERE id = '"
                    + payment.receiptId() + "'");
            expectSqlState(connection, sql, "UPDATE invoice SET pdf_bytes = decode('25504447', 'hex') "
                    + "WHERE id = '" + invoiceId + "'", "23514");
            connection.rollback();
        }
    }

    @Test
    void actorReferencesAndRuntimeColumnGrantsRemainRestricted() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertOrder(sql);
            UUID invoiceId = issueInvoice(sql, fixture);
            pay(sql, fixture, invoiceId);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            expectSqlState(connection, sql, "DELETE FROM app_user WHERE id = '" + fixture.cashierId() + "'",
                    "23503");
            connection.rollback();
        }
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_column_privilege(current_user, 'invoice', 'snapshot_json', 'UPDATE')",
                Boolean.class)));
        assertTrue(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_column_privilege(current_user, 'invoice', 'pdf_bytes', 'UPDATE')",
                Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'order_payment', 'DELETE')", Boolean.class)));
        assertEquals("bytea", runtime.queryForObject(
                "SELECT atttypid::regtype::text FROM pg_attribute WHERE attrelid = 'invoice'::regclass "
                        + "AND attname = 'pdf_bytes'", String.class));
    }

    private UUID queryUuid(Statement sql, String query) throws SQLException {
        try (ResultSet row = sql.executeQuery(query)) {
            assertTrue(row.next());
            UUID value = row.getObject(1, UUID.class);
            assertFalse(row.next());
            return value;
        }
    }

    private String queryNumberValue(Statement sql, String table, UUID id) throws SQLException {
        try (ResultSet row = sql.executeQuery(
                "SELECT number_value FROM " + table + " WHERE id = '" + id + "'")) {
            assertTrue(row.next());
            String value = row.getString(1);
            assertFalse(row.next());
            return value;
        }
    }
}
