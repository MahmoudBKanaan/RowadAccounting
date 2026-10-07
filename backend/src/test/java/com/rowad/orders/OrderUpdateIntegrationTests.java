package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

/** Committed PostgreSQL tests exercise deferred totals, historical snapshots and guards. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderUpdateIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService queries;
    @Autowired private TransactionTemplate transactions;
    private UUID creator;
    private UUID other;
    private UUID manager;
    private UUID catalogItem;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE");
        other = user("EMPLOYEE");
        manager = user("SYSTEM_MANAGER");
        catalogItem = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف أصلي',?,'PRODUCT','قطعة',115.00,true)", catalogItem, PRINTING);
        actor(creator);
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void editKeepsOldSnapshotUntilExplicitRefreshAndCommitsOneEvent() {
        UUID id = create();
        var before = queries.detail(id);
        UUID savedLine = before.lines().getFirst().id();
        jdbc.update("UPDATE catalog_item SET name_ar='صنف جديد',gross_price=230.00,version=version+1 "
                + "WHERE id=?", catalogItem);

        var changed = orders.update(id, 0, update(savedLine, null, false, "3.000"));
        assertEquals(1, changed.version());
        assertEquals("345.00", changed.grossTotal().asJson());
        var retained = queries.detail(id);
        assertEquals(savedLine, retained.lines().getFirst().id());
        assertEquals("صنف أصلي", retained.lines().getFirst().nameAr());
        assertEquals("115.00", retained.lines().getFirst().catalogUnitGross().asJson());
        assertEquals(0L, retained.lines().getFirst().catalogVersion());
        assertEquals("ملاحظة معدلة", retained.lines().getFirst().note());
        assertEquals("عميل معدل", retained.customerName());

        var refreshed = orders.update(id, 1, update(savedLine, 1L, true, "1.000"));
        assertEquals(2, refreshed.version());
        assertEquals("230.00", refreshed.grossTotal().asJson());
        var newSnapshot = queries.detail(id).lines().getFirst();
        assertEquals(savedLine, newSnapshot.id());
        assertEquals("صنف جديد", newSnapshot.nameAr());
        assertEquals(1L, newSnapshot.catalogVersion());
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_UPDATED'", Long.class, id));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM order_line WHERE order_id=?",
                Long.class, id));
    }

    @Test void staleVersionAndOtherActorsCannotEditOrEmitEvent() {
        UUID id = create();
        UUID line = queries.detail(id).lines().getFirst().id();
        orders.update(id, 0, update(line, null, false, "1.000"));
        BusinessRuleException stale = assertThrows(BusinessRuleException.class,
                () -> orders.update(id, 0, update(line, null, false, "2.000")));
        assertEquals(409, stale.status().value());
        actor(other);
        assertThrows(AccessDeniedException.class,
                () -> orders.update(id, 1, update(line, null, false, "2.000")));
        actor(manager);
        assertThrows(AccessDeniedException.class,
                () -> orders.update(id, 1, update(line, null, false, "2.000")));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_UPDATED'", Long.class, id));
    }

    @Test void editCannotClearCustomerNameOrMobile() {
        UUID id = create();
        UUID line = queries.detail(id).lines().getFirst().id();
        var valid = update(line, null, false, "1.000");
        var withoutName = new OrderUpdateRequest(" ", valid.customerPhone(),
                valid.buyerVatNumber(), valid.buyerAddress(), valid.pricingMode(),
                valid.discountPercent(), valid.items());
        var missingName = assertThrows(BusinessRuleException.class,
                () -> orders.update(id, 0, withoutName));
        assertEquals("BUYER_NAME_REQUIRED", missingName.code());
        var withoutPhone = new OrderUpdateRequest(valid.customerName(), null,
                valid.buyerVatNumber(), valid.buyerAddress(), valid.pricingMode(),
                valid.discountPercent(), valid.items());
        var missingPhone = assertThrows(BusinessRuleException.class,
                () -> orders.update(id, 0, withoutPhone));
        assertEquals("CUSTOMER_PHONE_REQUIRED", missingPhone.code());
        assertEquals(0, queries.detail(id).version());
    }

    @Test void addReorderAndRemoveLinesAtomicallyWithCatalogVersionCheck() {
        UUID id = create();
        UUID original = queries.detail(id).lines().getFirst().id();
        var badNew = new OrderUpdateRequest("عميل", "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderUpdateRequest.Line(null, catalogItem, 99L,
                        new QuantityAmount(new BigDecimal("1.000")), null, null, false)));
        BusinessRuleException staleCatalog = assertThrows(BusinessRuleException.class,
                () -> orders.update(id, 0, badNew));
        assertEquals("CATALOG_PRICE_CHANGED", staleCatalog.code());
        assertEquals(0, queries.detail(id).version());

        var addBeforeOld = new OrderUpdateRequest("عميل", "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderUpdateRequest.Line(null, catalogItem, 0L,
                                new QuantityAmount(new BigDecimal("2.000")), "جديد", null, false),
                        new OrderUpdateRequest.Line(original, catalogItem, null,
                                new QuantityAmount(new BigDecimal("1.000")), "قديم", null, false)));
        orders.update(id, 0, addBeforeOld);
        var lines = queries.detail(id).lines();
        assertEquals(2, lines.size());
        assertEquals("345.00", queries.detail(id).grossTotal().asJson());
        assertEquals(original, lines.get(1).id());
        assertNotEquals(original, lines.getFirst().id());

        orders.update(id, 1, new OrderUpdateRequest("عميل", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderUpdateRequest.Line(original, catalogItem,
                null, new QuantityAmount(new BigDecimal("1.000")), null, null, false))));
        assertEquals(1, queries.detail(id).lines().size());
        assertEquals(original, queries.detail(id).lines().getFirst().id());
    }

    @Test void issuedOrderRejectsEditEvenWhilePending() {
        UUID id = create();
        UUID line = queries.detail(id).lines().getFirst().id();
        UUID invoice = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                    + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                    + "nextval('invoice_number_seq'),?,CURRENT_TIMESTAMP,"
                    + "CAST('{}' AS jsonb),'لقطة اختبار','test-v1')", invoice, id, manager);
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                    invoice, id);
        });
        BusinessRuleException blocked = assertThrows(BusinessRuleException.class,
                () -> orders.update(id, 1, update(line, null, false, "2.000")));
        assertEquals(409, blocked.status().value());
    }

    @Test void twoCreatorsSessionsCompetingForSameVersionCommitOnlyOneEdit() throws Exception {
        UUID id = create();
        UUID line = queries.detail(id).lines().getFirst().id();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var submit = (java.util.function.Supplier<String>) () -> {
                actor(creator);
                ready.countDown();
                try {
                    if (!go.await(10, TimeUnit.SECONDS)) return "timeout";
                    orders.update(id, 0, update(line, null, false, "2.000"));
                    return "saved";
                } catch (BusinessRuleException stale) {
                    return stale.status().value() == 409 ? "conflict" : "unexpected";
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return "interrupted";
                } finally {
                    SecurityContextHolder.clearContext();
                }
            };
            var first = pool.submit(submit::get);
            var second = pool.submit(submit::get);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            assertEquals(java.util.Set.of("saved", "conflict"),
                    java.util.Set.of(first.get(15, TimeUnit.SECONDS),
                            second.get(15, TimeUnit.SECONDS)));
        }
        assertEquals(1, queries.detail(id).version());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_UPDATED'", Long.class, id));
    }

    private UUID create() {
        var request = new OrderCreateRequestDto("عميل", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderItemRequestDto(catalogItem, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null)));
        return orders.create(request, "update-" + UUID.randomUUID()).resourceId();
    }

    private OrderUpdateRequest update(UUID savedLine, Long catalogVersion,
            boolean refresh, String quantity) {
        return new OrderUpdateRequest("عميل معدل", "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderUpdateRequest.Line(savedLine, catalogItem, catalogVersion,
                        new QuantityAmount(new BigDecimal(quantity)), "ملاحظة معدلة",
                        null, refresh)));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "update" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار','test',false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}
