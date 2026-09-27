package com.rowad.catalog;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderLineSnapshotService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/** Historical line, category and issued-document invariants on real disposable PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CatalogHistoryITTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID DESIGN = UUID.fromString("00000000-0000-4000-8000-000000000004");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CatalogRepository catalog;
    @Autowired private OrderLineSnapshotService snapshots;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private BusinessMutationInterceptor mutations;
    @Autowired private PlatformTransactionManager transactionManager;
    private CatalogService testCatalogCommands;
    private UUID actorId;

    @BeforeEach
    void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        actorId = UUID.randomUUID();
        String username = "history" + actorId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'موظف اختبار','test',false)",
                actorId, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), actorId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(actorId, 0), null, List.of()));
        testCatalogCommands = new CatalogService(catalog, authorization,
                new CatalogManageAccess(authorization) { @Override public void requireManage() {} },
                mutations, transactionManager);
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void referencedItemRetiresButLineCategoryAndIssuedInvoiceKeepOriginalSnapshots() {
        UUID itemId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID lineId = UUID.randomUUID();
        UUID invoiceId = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'لوحة تاريخية',?,'PRODUCT','قطعة',115.00,true)", itemId, PRINTING);
        CatalogRepository.Item original = catalog.find(itemId, false);
        OrderLineSnapshotService.Snapshot captured = snapshots.captureForNewLine(
                itemId, original.version(), new BigDecimal("115.00"));
        assertEquals(original.version(), captured.catalogVersion());
        assertEquals("الطباعة", captured.categoryNameAr());
        jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) "
                + "VALUES (?,nextval('order_number_seq'),?,'CATALOG',0,115.00,0.00,100.00,15.00,115.00)",
                orderId, actorId);
        jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,"
                + "unit_snapshot,catalog_price_gross_snapshot,catalog_version_snapshot,"
                + "applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                + "discount_amount,net_amount,vat_amount,gross_after_discount) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,1.000,15,115.00,0.00,100.00,15.00,115.00)",
                lineId, orderId, 1, captured.catalogItemId(), captured.categoryId(),
                captured.categoryCode(), captured.categoryNameAr(), captured.kind().name(),
                captured.nameAr(), captured.unit(), captured.catalogPriceGross(),
                captured.catalogVersion(), captured.catalogPriceGross());
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");

        CatalogService.ItemView changed = testCatalogCommands.update(itemId, original.version(),
                new CatalogService.ItemInput("اسم حديث", DESIGN, "SERVICE", "خدمة",
                        new BigDecimal("200.00"), true));
        assertEquals("CATALOG_PRICE_CHANGED", assertThrows(BusinessRuleException.class,
                () -> snapshots.captureForEligibleRefresh(orderId, lineId, 0,
                        original.version(), new BigDecimal("115.00"))).code());
        OrderLineSnapshotService.Snapshot refresh = snapshots.captureForEligibleRefresh(
                orderId, lineId, 0, changed.version(), new BigDecimal("200.00"));
        assertEquals("اسم حديث", refresh.nameAr());
        assertEquals("DESIGN", refresh.categoryCode());
        assertEquals("لوحة تاريخية", lineName(lineId)); // Candidate did not silently rewrite a saved line.

        jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
        jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                + "snapshot_json,snapshot_html,template_version) VALUES "
                + "(?,?,nextval('invoice_number_seq'),?,CURRENT_TIMESTAMP,"
                + "'{\"lineName\":\"لوحة تاريخية\",\"gross\":\"115.00\"}'::jsonb,"
                + "'<p>لوحة تاريخية — 115.00</p>','v1')", invoiceId, orderId, actorId);
        jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                invoiceId, orderId);
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
        assertEquals("ACTION_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> snapshots.captureForEligibleRefresh(orderId, lineId, 1,
                        changed.version(), new BigDecimal("200.00"))).code());

        jdbc.update("UPDATE catalog_category SET name_ar='طباعة حديثة',version=version+1 "
                + "WHERE id=?", PRINTING);
        testCatalogCommands.retireOrDelete(itemId, changed.version());
        assertNotNull(catalog.find(itemId, false));
        assertFalse(catalog.find(itemId, false).active());
        assertEquals("لوحة تاريخية", lineName(lineId));
        assertEquals("الطباعة", jdbc.queryForObject(
                "SELECT category_name_snapshot FROM order_line WHERE id=?", String.class, lineId));
        assertEquals("PRINTING", jdbc.queryForObject(
                "SELECT category_code_snapshot FROM order_line WHERE id=?", String.class, lineId));
        assertEquals(original.version(), jdbc.queryForObject(
                "SELECT catalog_version_snapshot FROM order_line WHERE id=?", Long.class, lineId));
        assertEquals(new BigDecimal("115.00"), jdbc.queryForObject(
                "SELECT catalog_price_gross_snapshot FROM order_line WHERE id=?",
                BigDecimal.class, lineId));
        assertEquals("لوحة تاريخية", jdbc.queryForObject(
                "SELECT snapshot_json ->> 'lineName' FROM invoice WHERE id=?",
                String.class, invoiceId));
        assertEquals("<p>لوحة تاريخية — 115.00</p>", jdbc.queryForObject(
                "SELECT snapshot_html FROM invoice WHERE id=?", String.class, invoiceId));
    }

    @Test
    void unusedCustomItemDeletesAndStaleSelectionCannotCreateNewSnapshot() {
        UUID itemId = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'عنصر مؤقت',?,'PRODUCT','قطعة',10.00,true)", itemId, PRINTING);
        CatalogRepository.Item item = catalog.find(itemId, false);
        assertEquals("CATALOG_PRICE_CHANGED", assertThrows(BusinessRuleException.class,
                () -> snapshots.captureForNewLine(itemId, item.version(),
                        new BigDecimal("11.00"))).code());
        testCatalogCommands.retireOrDelete(itemId, item.version());
        assertNull(catalog.find(itemId, false));
        assertEquals("CATALOG_ITEM_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> snapshots.captureForNewLine(itemId, item.version(),
                        new BigDecimal("10.00"))).code());
    }

    private String lineName(UUID lineId) {
        return jdbc.queryForObject("SELECT name_snapshot FROM order_line WHERE id=?",
                String.class, lineId);
    }
}
