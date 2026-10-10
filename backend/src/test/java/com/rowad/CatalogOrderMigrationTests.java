package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CatalogOrderMigrationTests {
    private static final String PRINTING_CATEGORY = "00000000-0000-4000-8000-000000000001";
    private static final String DESIGN_CATEGORY = "00000000-0000-4000-8000-000000000004";

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate runtime;

    private Connection migratorTransaction() throws SQLException {
        Connection connection = DriverManager.getConnection(
                System.getenv("ROWAD_DB_URL"), System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
        connection.setAutoCommit(false);
        return connection;
    }

    private record Fixture(UUID orderId, UUID itemId, UUID userId) {}

    private Fixture insertExampleOrder(Statement sql) throws SQLException {
        UUID userId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String username = "test" + userId.toString().replace("-", "");
        sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                + "VALUES ('" + userId + "', '" + username + "', '" + username
                + "', 'موظف تجريبي', 'test-only-hash')");
        sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active) "
                + "VALUES ('" + itemId + "', 'لوحة تجريبية', '" + PRINTING_CATEGORY
                + "', 'PRODUCT', 'قطعة', 115.00, true)");
        sql.executeUpdate("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, gross_total) "
                + "VALUES ('" + orderId + "', nextval('order_number_seq'), '" + userId
                + "', 'CATALOG', 10, 230.00, 23.00, 180.00, 27.00, 207.00)");
        sql.executeUpdate("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, unit_snapshot, "
                + "catalog_price_gross_snapshot, applied_unit_price_gross, quantity, note, vat_rate_pct, "
                + "gross_before_discount, discount_amount, net_amount, vat_amount, gross_after_discount) "
                + "VALUES ('" + UUID.randomUUID() + "', '" + orderId + "', 1, '" + itemId + "', '"
                + PRINTING_CATEGORY + "', 'PRINTING', 'الطباعة', 'PRODUCT', 'لوحة تجريبية', 'قطعة', "
                + "115.00, 115.00, 2.000, 'مقاس خاص', 15, 230.00, 23.00, 180.00, 27.00, 207.00)");
        return new Fixture(orderId, itemId, userId);
    }

    private void markPaid(Statement sql, Fixture fixture) throws SQLException {
        UUID paymentId = UUID.randomUUID();
        sql.execute("SET CONSTRAINTS ALL DEFERRED");
        sql.executeUpdate("INSERT INTO order_payment (id, order_id, confirmed_by, paid_at, "
                + "net_amount, vat_amount, gross_amount) VALUES ('" + paymentId + "', '"
                + fixture.orderId() + "', '" + fixture.userId()
                + "', CURRENT_TIMESTAMP, 180.00, 27.00, 207.00)");
        sql.executeUpdate("INSERT INTO receipt (id, payment_id, order_id, number_value, issued_by, "
                + "issued_at, snapshot_json, snapshot_html, template_version) VALUES ('"
                + UUID.randomUUID() + "', '" + paymentId + "', '" + fixture.orderId()
                + "', nextval('receipt_number_seq'), '" + fixture.userId()
                + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>سند قبض تجريبي</p>', 'v1')");
        sql.executeUpdate("UPDATE sales_order SET status = 'PAID' WHERE id = '" + fixture.orderId() + "'");
        sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
    }

    @Test
    void categoryDefaultsHaveNoInventedCatalogPrices() {
        assertEquals(7, runtime.queryForObject("SELECT count(*) FROM catalog_category "
                + "WHERE code NOT LIKE 'WORKBOOK_%'", Integer.class));
        assertEquals("الطباعة", runtime.queryForObject(
                "SELECT name_ar FROM catalog_category WHERE code = 'PRINTING'", String.class));
        assertEquals(30, runtime.queryForObject("SELECT count(*) FROM catalog_item "
                + "WHERE source_code IS NULL", Integer.class));
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM catalog_item WHERE source_code IS NULL "
                + "AND (active OR gross_price IS NOT NULL)", Integer.class));
        assertTrue(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_sequence_privilege(current_user, 'order_number_seq', 'USAGE')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_sequence_privilege(current_user, 'order_number_seq', 'UPDATE')", Boolean.class)));
    }

    @Test
    void arabicLineSnapshotsSurviveLiveCatalogChanges() throws Exception {
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            sql.executeUpdate("UPDATE catalog_item SET name_ar = 'اسم جديد', unit = 'خدمة', "
                    + "kind = 'SERVICE', gross_price = 200.00, category_id = '" + DESIGN_CATEGORY
                    + "' WHERE id = '" + fixture.itemId() + "'");
            sql.executeUpdate("UPDATE catalog_category SET name_ar = 'اسم فئة جديد' "
                    + "WHERE id = '" + PRINTING_CATEGORY + "'");
            try (ResultSet row = sql.executeQuery("SELECT name_snapshot, unit_snapshot, "
                    + "category_code_snapshot, category_name_snapshot, kind_snapshot, "
                    + "catalog_price_gross_snapshot, applied_unit_price_gross, quantity, note, "
                    + "gross_after_discount, vat_rate_pct FROM order_line WHERE order_id = '"
                    + fixture.orderId() + "'")) {
                assertTrue(row.next());
                assertEquals("لوحة تجريبية", row.getString(1));
                assertEquals("قطعة", row.getString(2));
                assertEquals("PRINTING", row.getString(3));
                assertEquals("الطباعة", row.getString(4));
                assertEquals("PRODUCT", row.getString(5));
                assertEquals(new BigDecimal("115.00"), row.getBigDecimal(6));
                assertEquals(new BigDecimal("115.00"), row.getBigDecimal(7));
                assertEquals(new BigDecimal("2.000"), row.getBigDecimal(8));
                assertEquals("مقاس خاص", row.getString(9));
                assertEquals(new BigDecimal("207.00"), row.getBigDecimal(10));
                assertEquals(15, row.getShort(11));
                assertFalse(row.next());
            }
            connection.rollback();
        }
    }

    @Test
    void mismatchedLineAndOrderTotalsFailDeferredCheck() throws Exception {
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            sql.executeUpdate("UPDATE sales_order SET discount_pct = 0, total_before_discount = 115.00, "
                    + "discount_amount = 0.00, net_amount = 100.00, vat_amount = 15.00, gross_total = 115.00 "
                    + "WHERE id = '" + fixture.orderId() + "'");
            assertThrows(SQLException.class, () -> sql.execute("SET CONSTRAINTS ALL IMMEDIATE"));
            connection.rollback();
        }
    }

    @Test
    void activeCatalogItemsRequireAConfiguredInclusivePrice() throws Exception {
        UUID itemId = UUID.randomUUID();
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit) VALUES ('"
                    + itemId + "', 'صنف غير مهيأ', '" + PRINTING_CATEGORY + "', 'PRODUCT', 'قطعة')");
            try (ResultSet row = sql.executeQuery("SELECT active, gross_price FROM catalog_item WHERE id = '"
                    + itemId + "'")) {
                assertTrue(row.next());
                assertFalse(row.getBoolean(1));
                assertEquals(null, row.getBigDecimal(2));
            }
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "UPDATE catalog_item SET active = true WHERE id = '" + itemId + "'"));
            connection.rollback();
        }
    }

    @Test
    void duplicateLinePositionsAndManualDiscountAreRejected() throws Exception {
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                            + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, "
                            + "unit_snapshot, catalog_price_gross_snapshot, applied_unit_price_gross, "
                            + "quantity, vat_rate_pct, gross_before_discount, discount_amount, net_amount, "
                            + "vat_amount, gross_after_discount) VALUES ('" + UUID.randomUUID() + "', '"
                            + fixture.orderId() + "', 1, '" + fixture.itemId() + "', '"
                            + PRINTING_CATEGORY + "', 'PRINTING', 'الطباعة', 'PRODUCT', 'لوحة تجريبية', "
                            + "'قطعة', 115.00, 115.00, 2.000, 15, 230.00, 23.00, 180.00, 27.00, 207.00)"));
            connection.rollback();
        }
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "UPDATE sales_order SET pricing_mode = 'MANUAL' WHERE id = '" + fixture.orderId() + "'"));
            connection.rollback();
        }
    }

    @Test
    void paidOrderLinesAndCommercialFieldsAreLocked() throws Exception {
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            markPaid(sql, fixture);
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "UPDATE order_line SET note = 'تعديل ممنوع' WHERE order_id = '" + fixture.orderId() + "'"));
            connection.rollback();
        }
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            markPaid(sql, fixture);
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "UPDATE sales_order SET customer_name = 'اسم آخر' WHERE id = '" + fixture.orderId() + "'"));
            connection.rollback();
        }
    }

    @Test
    void pendingOrderCanBeDeletedWithLinesButPaidOrderCannot() throws Exception {
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            assertEquals(1, sql.executeUpdate(
                    "DELETE FROM sales_order WHERE id = '" + fixture.orderId() + "'"));
            try (ResultSet row = sql.executeQuery("SELECT count(*) FROM order_line WHERE order_id = '"
                    + fixture.orderId() + "'")) {
                assertTrue(row.next());
                assertEquals(0, row.getInt(1));
            }
            connection.rollback();
        }
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertExampleOrder(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            markPaid(sql, fixture);
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "DELETE FROM sales_order WHERE id = '" + fixture.orderId() + "'"));
            connection.rollback();
        }
    }

    @Test
    void schemaUsesExactNumericTypesAndHasNoExcludedLinkage() {
        assertEquals("16:2", runtime.queryForObject("SELECT numeric_precision || ':' || numeric_scale "
                + "FROM information_schema.columns WHERE table_schema = current_schema() "
                + "AND table_name = 'order_line' "
                + "AND column_name = 'gross_after_discount'", String.class));
        assertEquals("12:3", runtime.queryForObject("SELECT numeric_precision || ':' || numeric_scale "
                + "FROM information_schema.columns WHERE table_schema = current_schema() "
                + "AND table_name = 'order_line' "
                + "AND column_name = 'quantity'", String.class));
        assertEquals(0, runtime.queryForObject("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_schema = current_schema() AND table_name = 'sales_order' "
                + "AND column_name IN "
                + "('task_id', 'payment_method', 'stock_balance', 'fulfilment_status')", Integer.class));
        assertEquals(0, runtime.queryForObject("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_schema = current_schema() AND table_name = 'order_line' "
                + "AND column_name = 'task_id'", Integer.class));
        assertEquals("0:99999999:1:false:1", runtime.queryForObject(
                "SELECT min_value || ':' || max_value || ':' || increment_by || ':' || cycle || ':' || cache_size "
                        + "FROM pg_sequences WHERE schemaname = 'public' AND sequencename = 'order_number_seq'",
                String.class));
    }
}
