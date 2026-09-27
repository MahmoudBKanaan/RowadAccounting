package com.rowad.orders.pricing;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.testing.DisposableDatabaseGuard;
import com.rowad.orders.PricingMode;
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
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class PricingModeResolverITTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PricingModeResolver resolver;
    private UUID actorId;
    private UUID itemId;

    @BeforeEach
    void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        actorId = UUID.randomUUID();
        itemId = UUID.randomUUID();
        String username = "price" + actorId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'موظف اختبار','test',false)",
                actorId, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), actorId);
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'طباعة اختبار',?,'PRODUCT','قطعة',115.00,true)", itemId, PRINTING);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(actorId, 0), null, List.of()));
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void catalogPriceComesFromDatabaseAndInvalidModeCombinationsFail() {
        var line = new PricingModeResolver.LineSelection(itemId, null, 0L,
                new BigDecimal("2.000"), null, false);
        var catalog = resolver.forNewOrder(PricingMode.CATALOG, 10, List.of(line));
        assertEquals(new BigDecimal("230.00"), catalog.totals().totalBeforeDiscount());
        assertEquals(new BigDecimal("207.00"), catalog.totals().grossTotal());
        assertEquals(new BigDecimal("115.00"), catalog.snapshots().getFirst().catalogPriceGross());

        assertCode("CATALOG_PRICE_OVERRIDE", () -> resolver.forNewOrder(PricingMode.CATALOG,
                0, List.of(new PricingModeResolver.LineSelection(itemId, null, 0L,
                        BigDecimal.ONE, new BigDecimal("999.00"), false))));
        assertCode("PRICING_DISCOUNT_INVALID", () -> resolver.forNewOrder(
                PricingMode.CATALOG, 7, List.of(line)));
        assertCode("PRICING_DISCOUNT_INVALID", () -> resolver.forNewOrder(
                PricingMode.MANUAL, 5, List.of(new PricingModeResolver.LineSelection(
                        itemId, null, 0L, BigDecimal.ONE, new BigDecimal("90.00"), false))));
        assertCode("MANUAL_PRICE_REQUIRED", () -> resolver.forNewOrder(
                PricingMode.MANUAL, 0, List.of(line)));
        var manual = resolver.forNewOrder(PricingMode.MANUAL, 0,
                List.of(new PricingModeResolver.LineSelection(itemId, null, 0L,
                        BigDecimal.ONE, new BigDecimal("90.00"), false)));
        assertEquals(new BigDecimal("90.00"), manual.totals().grossTotal());
        assertEquals(new BigDecimal("115.00"), manual.snapshots().getFirst().catalogPriceGross());
    }

    @Test
    void savedSnapshotSurvivesCatalogChangeUntilExplicitEligibleRefreshAndModeSwitch() {
        UUID orderId = UUID.randomUUID();
        UUID lineId = UUID.randomUUID();
        jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) "
                + "VALUES (?,nextval('order_number_seq'),?,'CATALOG',0,115,0,100,15,115)",
                orderId, actorId);
        jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,"
                + "unit_snapshot,catalog_price_gross_snapshot,catalog_version_snapshot,"
                + "applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                + "discount_amount,net_amount,vat_amount,gross_after_discount) "
                + "VALUES (?,?,1,?,?,'PRINTING','الطباعة','PRODUCT','طباعة اختبار',"
                + "'قطعة',115,0,115,1,15,115,0,100,15,115)", lineId, orderId, itemId, PRINTING);
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
        jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
        jdbc.update("UPDATE catalog_item SET gross_price=200,version=version+1 WHERE id=?", itemId);
        var saved = new PricingModeResolver.LineSelection(itemId, lineId, null,
                BigDecimal.ONE, null, false);
        assertEquals(new BigDecimal("115.00"), resolver.forEligibleEdit(orderId, 0,
                PricingMode.CATALOG, 0, List.of(saved)).totals().grossTotal());
        var manual = resolver.switchModeForEligibleEdit(orderId, 0, PricingMode.MANUAL, 10,
                List.of(new PricingModeResolver.LineSelection(itemId, lineId, null,
                        BigDecimal.ONE, new BigDecimal("150.00"), false)));
        assertEquals(0, manual.totals().discountPercent());
        assertEquals(new BigDecimal("150.00"), manual.totals().grossTotal());
        var back = resolver.switchModeForEligibleEdit(orderId, 0, PricingMode.CATALOG, 0,
                List.of(new PricingModeResolver.LineSelection(itemId, lineId, null,
                        BigDecimal.ONE, new BigDecimal("150.00"), false)));
        assertEquals(new BigDecimal("115.00"), back.totals().grossTotal());
        var refreshed = resolver.forEligibleEdit(orderId, 0, PricingMode.CATALOG, 0,
                List.of(new PricingModeResolver.LineSelection(itemId, lineId, 1L,
                        BigDecimal.ONE, null, true)));
        assertEquals(new BigDecimal("200.00"), refreshed.totals().grossTotal());
        assertEquals(new BigDecimal("115.00"), jdbc.queryForObject(
                "SELECT catalog_price_gross_snapshot FROM order_line WHERE id=?",
                BigDecimal.class, lineId));
        assertCode("CATALOG_PRICE_CHANGED", () -> resolver.forEligibleEdit(orderId, 0,
                PricingMode.CATALOG, 0, List.of(new PricingModeResolver.LineSelection(
                        itemId, lineId, 0L, BigDecimal.ONE, null, true))));
    }

    private static void assertCode(String expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(BusinessRuleException.class, action).code());
    }
}
