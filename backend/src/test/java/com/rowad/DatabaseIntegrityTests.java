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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Direct SQL through rowad_runtime against the marked disposable PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class DatabaseIntegrityTests {
    private static final String PRINTING_CATEGORY = "00000000-0000-4000-8000-000000000001";

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    private record Fixture(UUID orderId, UUID lineId, UUID userId) {}
    private record Payment(UUID paymentId, UUID receiptId) {}

    private Connection runtimeTransaction() throws SQLException {
        Connection connection = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_RUNTIME_USER"), System.getenv("ROWAD_DB_RUNTIME_PASSWORD"));
        connection.setAutoCommit(false);
        return connection;
    }

    private Fixture pendingOrder(Statement sql) throws SQLException {
        UUID user = UUID.randomUUID();
        UUID item = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID line = UUID.randomUUID();
        String username = "test" + user.toString().replace("-", "");
        sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                + "VALUES ('" + user + "', '" + username + "', '" + username
                + "', 'موظف تجريبي', 'test-only-hash')");
        sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active) "
                + "VALUES ('" + item + "', 'صنف تجريبي', '" + PRINTING_CATEGORY
                + "', 'PRODUCT', 'قطعة', 115.00, true)");
        sql.executeUpdate("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, gross_total) "
                + "VALUES ('" + order + "', nextval('order_number_seq'), '" + user
                + "', 'CATALOG', 0, 115.00, 0.00, 100.00, 15.00, 115.00)");
        sql.executeUpdate("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, unit_snapshot, "
                + "catalog_price_gross_snapshot, applied_unit_price_gross, quantity, vat_rate_pct, "
                + "gross_before_discount, discount_amount, net_amount, vat_amount, gross_after_discount) "
                + "VALUES ('" + line + "', '" + order + "', 1, '" + item + "', '"
                + PRINTING_CATEGORY + "', 'PRINTING', 'الطباعة', 'PRODUCT', 'صنف تجريبي', 'قطعة', "
                + "115.00, 115.00, 1.000, 15, 115.00, 0.00, 100.00, 15.00, 115.00)");
        return new Fixture(order, line, user);
    }

    private UUID issueInvoice(Statement sql, Fixture fixture) throws SQLException {
        UUID invoice = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO invoice (id, order_id, number_value, issued_by, issued_at, "
                + "snapshot_json, snapshot_html, template_version) VALUES ('" + invoice + "', '"
                + fixture.orderId() + "', nextval('invoice_number_seq'), '" + fixture.userId()
                + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>فاتورة</p>', 'v1')");
        sql.executeUpdate("UPDATE sales_order SET invoice_id = '" + invoice + "' WHERE id = '"
                + fixture.orderId() + "'");
        return invoice;
    }

    private Payment pay(Statement sql, Fixture fixture, UUID invoice) throws SQLException {
        UUID payment = UUID.randomUUID();
        UUID receipt = UUID.randomUUID();
        String invoiceReference = invoice == null ? "NULL" : "'" + invoice + "'";
        sql.executeUpdate("INSERT INTO order_payment (id, order_id, confirmed_by, paid_at, "
                + "net_amount, vat_amount, gross_amount) VALUES ('" + payment + "', '"
                + fixture.orderId() + "', '" + fixture.userId()
                + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)");
        sql.executeUpdate("INSERT INTO receipt (id, payment_id, order_id, invoice_id, number_value, "
                + "issued_by, issued_at, snapshot_json, snapshot_html, template_version) VALUES ('"
                + receipt + "', '" + payment + "', '" + fixture.orderId() + "', "
                + invoiceReference + ", nextval('receipt_number_seq'), '" + fixture.userId()
                + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>سند قبض</p>', 'v1')");
        sql.executeUpdate("UPDATE sales_order SET status = 'PAID' WHERE id = '"
                + fixture.orderId() + "'");
        return new Payment(payment, receipt);
    }

    private void rejected(Connection connection, Statement sql, String command, String state)
            throws SQLException {
        Savepoint before = connection.setSavepoint();
        SQLException failure = assertThrows(SQLException.class, () -> sql.executeUpdate(command));
        assertEquals(state, failure.getSQLState(), command);
        connection.rollback(before);
    }

    @Test
    void inputBoundsAndRateSnapshotRejectDirectRuntimeWrites() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            rejected(connection, sql, "UPDATE sales_order SET pricing_mode = 'OTHER' WHERE id = '"
                    + fixture.orderId() + "'", "23514");
            rejected(connection, sql, "UPDATE sales_order SET discount_pct = 7 WHERE id = '"
                    + fixture.orderId() + "'", "23514");
            rejected(connection, sql, "UPDATE sales_order SET customer_phone = '05123' WHERE id = '"
                    + fixture.orderId() + "'", "23514");
            rejected(connection, sql, "UPDATE sales_order SET gross_total = 100000000.01 WHERE id = '"
                    + fixture.orderId() + "'", "23514");
            rejected(connection, sql, "UPDATE order_line SET quantity = 0 WHERE id = '"
                    + fixture.lineId() + "'", "23514");
            rejected(connection, sql, "UPDATE order_line SET applied_unit_price_gross = 1000000.01 "
                    + "WHERE id = '" + fixture.lineId() + "'", "23514");
            rejected(connection, sql, "UPDATE order_line SET vat_rate_pct = 0 WHERE id = '"
                    + fixture.lineId() + "'", "23514");
            rejected(connection, sql, "UPDATE order_line SET applied_unit_price_gross = 0.01, "
                    + "quantity = 0.001, gross_before_discount = 0.00, net_amount = 0.00, "
                    + "vat_amount = 0.00, gross_after_discount = 0.00 WHERE id = '"
                    + fixture.lineId() + "'", "23514");
            connection.rollback();
        }
    }

    @Test
    void lineAndOrderTotalsMustMatchAtCommit() throws Exception {
        UUID order;
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            order = fixture.orderId();
            sql.executeUpdate("UPDATE sales_order SET total_before_discount = 116.00, "
                    + "net_amount = 101.00, gross_total = 116.00 WHERE id = '" + order + "'");
            SQLException failure = assertThrows(SQLException.class, connection::commit);
            assertEquals("23514", failure.getSQLState());
            connection.rollback();
        }
        try (Connection read = runtimeTransaction(); Statement sql = read.createStatement();
             ResultSet row = sql.executeQuery("SELECT count(*) FROM sales_order WHERE id = '" + order + "'")) {
            assertTrue(row.next());
            assertEquals(0, row.getInt(1));
        }
    }

    @Test
    void paidAndRefundedStatesNeedTheirEventsAtCommit() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            sql.executeUpdate("UPDATE sales_order SET status = 'PAID' WHERE id = '"
                    + fixture.orderId() + "'");
            SQLException failure = assertThrows(SQLException.class, connection::commit);
            assertEquals("23514", failure.getSQLState());
            connection.rollback();
        }
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            pay(sql, fixture, null);
            sql.executeUpdate("UPDATE sales_order SET status = 'REFUNDED' WHERE id = '"
                    + fixture.orderId() + "'");
            SQLException failure = assertThrows(SQLException.class, connection::commit);
            assertEquals("23514", failure.getSQLState());
            connection.rollback();
        }
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            UUID payment = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO order_payment (id, order_id, confirmed_by, paid_at, "
                    + "net_amount, vat_amount, gross_amount) VALUES ('" + payment + "', '"
                    + fixture.orderId() + "', '" + fixture.userId()
                    + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)");
            SQLException failure = assertThrows(SQLException.class, connection::commit);
            assertEquals("23514", failure.getSQLState());
            connection.rollback();
        }
    }

    @Test
    void issuanceLocksPendingLinesAndPaidTransitionCannotRewriteCommercialData() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            sql.executeUpdate("UPDATE order_line SET note = 'تعديل قبل الإصدار' WHERE id = '"
                    + fixture.lineId() + "'");
            UUID invoice = issueInvoice(sql, fixture);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            rejected(connection, sql, "UPDATE order_line SET note = 'تعديل ممنوع' WHERE id = '"
                    + fixture.lineId() + "'", "23514");
            rejected(connection, sql, "INSERT INTO order_line (id, order_id, position, catalog_item_id, "
                    + "category_id, category_code_snapshot, category_name_snapshot, kind_snapshot, "
                    + "name_snapshot, unit_snapshot, catalog_price_gross_snapshot, applied_unit_price_gross, "
                    + "quantity, vat_rate_pct, gross_before_discount, discount_amount, net_amount, "
                    + "vat_amount, gross_after_discount) SELECT '" + UUID.randomUUID() + "', order_id, 2, "
                    + "catalog_item_id, category_id, category_code_snapshot, category_name_snapshot, "
                    + "kind_snapshot, name_snapshot, unit_snapshot, catalog_price_gross_snapshot, "
                    + "applied_unit_price_gross, quantity, vat_rate_pct, gross_before_discount, "
                    + "discount_amount, net_amount, vat_amount, gross_after_discount FROM order_line "
                    + "WHERE id = '" + fixture.lineId() + "'", "23514");
            rejected(connection, sql, "DELETE FROM order_line WHERE id = '" + fixture.lineId() + "'", "23514");
            rejected(connection, sql, "UPDATE sales_order SET customer_name = 'اسم آخر' WHERE id = '"
                    + fixture.orderId() + "'", "23514");
            rejected(connection, sql, "UPDATE sales_order SET version = version + 1 WHERE id = '"
                    + fixture.orderId() + "'", "23514");
            rejected(connection, sql, "DELETE FROM sales_order WHERE id = '" + fixture.orderId() + "'", "23514");
            assertTrue(invoice != null);
            connection.rollback();
        }
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            rejected(connection, sql, "UPDATE sales_order SET status = 'PAID', "
                    + "customer_name = 'تغيير خفي' WHERE id = '" + fixture.orderId() + "'", "23514");
            connection.rollback();
        }
    }

    @Test
    void runtimeCannotMutateFinancialHistoryButCanFillBoundedPdfCache() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = pendingOrder(sql);
            UUID invoice = issueInvoice(sql, fixture);
            Payment payment = pay(sql, fixture, invoice);
            UUID refund = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO order_refund (id, order_id, payment_id, confirmed_by, refunded_at, "
                    + "net_amount, vat_amount, gross_amount) VALUES ('" + refund + "', '"
                    + fixture.orderId() + "', '" + payment.paymentId() + "', '" + fixture.userId()
                    + "', CURRENT_TIMESTAMP, 100.00, 15.00, 115.00)");
            sql.executeUpdate("UPDATE sales_order SET status = 'REFUNDED' WHERE id = '"
                    + fixture.orderId() + "'");
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            rejected(connection, sql, "UPDATE invoice SET snapshot_html = '<p>مزور</p>' WHERE id = '"
                    + invoice + "'", "42501");
            rejected(connection, sql, "DELETE FROM invoice WHERE id = '" + invoice + "'", "42501");
            rejected(connection, sql, "UPDATE receipt SET snapshot_html = '<p>مزور</p>' WHERE id = '"
                    + payment.receiptId() + "'", "42501");
            rejected(connection, sql, "DELETE FROM receipt WHERE id = '" + payment.receiptId() + "'", "42501");
            rejected(connection, sql, "UPDATE order_payment SET gross_amount = 1.00 WHERE id = '"
                    + payment.paymentId() + "'", "42501");
            rejected(connection, sql, "DELETE FROM order_payment WHERE id = '" + payment.paymentId()
                    + "'", "42501");
            rejected(connection, sql, "UPDATE order_refund SET gross_amount = 1.00 WHERE id = '"
                    + refund + "'", "42501");
            rejected(connection, sql, "DELETE FROM order_refund WHERE id = '" + refund + "'", "42501");
            rejected(connection, sql, "UPDATE sales_order SET updated_at = CURRENT_TIMESTAMP + INTERVAL '1 day' "
                    + "WHERE id = '" + fixture.orderId() + "'", "23514");
            sql.executeUpdate("UPDATE invoice SET render_state = 'READY', "
                    + "pdf_bytes = decode('25504446', 'hex'), "
                    + "pdf_sha256 = encode(sha256(decode('25504446', 'hex')), 'hex'), "
                    + "rendered_at = CURRENT_TIMESTAMP, render_attempts = 1 WHERE id = '" + invoice + "'");
            rejected(connection, sql, "UPDATE invoice SET render_attempts = 2 WHERE id = '"
                    + invoice + "'", "23514");
            try (ResultSet row = sql.executeQuery("SELECT current_user, render_state FROM invoice WHERE id = '"
                    + invoice + "'")) {
                assertTrue(row.next());
                assertEquals("rowad_runtime", row.getString(1));
                assertEquals("READY", row.getString(2));
                assertFalse(row.next());
            }
            connection.rollback();
        }
    }
}
