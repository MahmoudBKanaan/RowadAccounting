package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.commands.CommandResult;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Real committed transactions: no enclosing test rollback hides deferred database checks. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderCreationIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private ObjectMapper json;
    private UUID employee;
    private UUID cashier;
    private UUID technician;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        employee = user("EMPLOYEE");
        cashier = user("CASHIER");
        technician = user("TECHNICIAN");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف طلب تجريبي',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void employeeCreationCommitsSnapshotsEventAndExactReplay() {
        actor(employee);
        String key = "create-" + UUID.randomUUID();
        CommandResult created = orders.create(request("CATALOG", 10, 0L, null), key);
        assertEquals(201, created.statusCode());
        JsonNode body = json.readTree(created.bodyJson());
        assertEquals(created.resourceId().toString(), body.get("id").asText());
        assertTrue(body.get("number").asText().matches("[0-9]{8}"));
        assertEquals("PENDING_PAYMENT", body.get("status").asText());
        assertEquals(employee.toString(), body.get("createdBy").asText());
        assertEquals("0512345678", body.get("customerPhone").asText());
        assertEquals("207.00", body.get("grossTotal").asText());
        assertEquals("180.00", body.get("netAmount").asText());
        assertEquals("27.00", body.get("vatAmount").asText());
        assertEquals("23.00", body.get("discountAmount").asText());
        assertEquals("2.000", body.get("lines").get(0).get("quantity").asText());
        assertEquals("115.00", body.get("lines").get(0).get("catalogUnitGross").asText());
        assertEquals("ملاحظة تجريبية", body.get("lines").get(0).get("note").asText());
        assertEquals(0L, body.get("version").asLong());
        assertTrue(body.get("availableActions").get(0).get("permitted").asBoolean());
        assertFalse(body.has("taskId"));
        assertFalse(body.has("paymentMethod"));
        assertFalse(body.has("fulfilmentState"));
        assertEquals(1L, count("sales_order", "id", created.resourceId()));
        assertEquals(1L, count("order_line", "order_id", created.resourceId()));
        assertEquals(0L, count("invoice", "order_id", created.resourceId()));
        assertEquals(0L, count("order_payment", "order_id", created.resourceId()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_CREATED'", Long.class, created.resourceId()));
        assertEquals("صنف طلب تجريبي", jdbc.queryForObject("SELECT name_snapshot FROM order_line "
                + "WHERE order_id=?", String.class, created.resourceId()));
        assertEquals(0L, jdbc.queryForObject("SELECT catalog_version_snapshot FROM order_line "
                + "WHERE order_id=?", Long.class, created.resourceId()));

        // Simulate the client losing the 201 response and retrying the same intended command.
        CommandResult replay = orders.create(request("CATALOG", 10, 0L, null), key);
        assertEquals(created, replay);
        assertEquals(1L, count("sales_order", "id", created.resourceId()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_CREATED'", Long.class, created.resourceId()));
        BusinessRuleException reused = assertThrows(BusinessRuleException.class,
                () -> orders.create(request("CATALOG", 0, 0L, null), key));
        assertEquals("IDEMPOTENCY_KEY_REUSED", reused.code());
    }

    @Test void cashierCanCreateManualOrderButTechnicianCannotCreateAnyOrder() {
        actor(cashier);
        CommandResult created = orders.create(request("MANUAL", 0, 0L, "80.00"),
                "cashier-" + UUID.randomUUID());
        JsonNode body = json.readTree(created.bodyJson());
        assertEquals("160.00", body.get("grossTotal").asText());
        assertEquals("MANUAL", body.get("pricingMode").asText());
        assertEquals("115.00", body.get("lines").get(0).get("catalogUnitGross").asText());
        assertEquals("80.00", body.get("lines").get(0).get("appliedUnitGross").asText());
        actor(technician);
        assertThrows(AccessDeniedException.class, () -> orders.create(
                request("CATALOG", 0, 0L, null), "technician-" + UUID.randomUUID()));
        assertEquals(0L, count("sales_order", "created_by", technician));
    }

    @Test void staleCatalogAndInvalidModeDoNotCommitOrderOrEvent() {
        actor(employee);
        long before = count("sales_order", "created_by", employee);
        BusinessRuleException stale = assertThrows(BusinessRuleException.class,
                () -> orders.create(request("CATALOG", 0, 99L, null),
                        "stale-" + UUID.randomUUID()));
        assertEquals("CATALOG_PRICE_CHANGED", stale.code());
        BusinessRuleException discount = assertThrows(BusinessRuleException.class,
                () -> orders.create(request("MANUAL", 5, 0L, "80.00"),
                        "invalid-" + UUID.randomUUID()));
        assertEquals("PRICING_DISCOUNT_INVALID", discount.code());
        assertEquals(before, count("sales_order", "created_by", employee));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "create" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار','test',false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private OrderCreateRequestDto request(String mode, int discount, long version, String manual) {
        return new OrderCreateRequestDto("عميل تجريبي", "٠٥١٢٣٤٥٦٧٨", null, null,
                mode, discount, List.of(new OrderItemRequestDto(item, version,
                new QuantityAmount(new BigDecimal("2.000")), "ملاحظة تجريبية",
                manual == null ? null : new MoneyAmount(new BigDecimal(manual)))));
    }

    private long count(String table, String field, UUID id) {
        // Identifiers are fixed test-only literals, never request parameters.
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + field + "=?",
                Long.class, id);
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}
