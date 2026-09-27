package com.rowad.orders;

import com.rowad.catalog.CatalogService;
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
    @Autowired private CatalogService catalog;
    @Autowired private ObjectMapper json;
    private UUID employee;
    private UUID cashier;
    private UUID technician;
    private UUID item;
    private String itemName;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        employee = user("EMPLOYEE");
        cashier = user("CASHIER");
        technician = user("TECHNICIAN");
        item = UUID.randomUUID();
        itemName = "صنف طلب تجريبي " + item;
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT','قطعة',115.00,true)", item, itemName, PRINTING);
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void employeeCreationCommitsSnapshotsEventAndExactReplay() {
        actor(employee);
        long categoryUsesBefore = usage("catalog_category_usage", "category_id", PRINTING);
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
        assertEquals(itemName, jdbc.queryForObject("SELECT name_snapshot FROM order_line "
                + "WHERE order_id=?", String.class, created.resourceId()));
        assertEquals(0L, jdbc.queryForObject("SELECT catalog_version_snapshot FROM order_line "
                + "WHERE order_id=?", Long.class, created.resourceId()));
        assertEquals(1L, usage("catalog_item_usage", "catalog_item_id", item));
        assertEquals(categoryUsesBefore + 1,
                usage("catalog_category_usage", "category_id", PRINTING));
        CatalogService.ItemView selectable = catalog.list(0, 100, itemName, false)
                .items().stream().filter(candidate -> candidate.id().equals(item))
                .findFirst().orElseThrow();
        assertEquals(1L, selectable.usageCount());
        assertEquals(categoryUsesBefore + 1, selectable.categoryUsageCount());

        // Simulate the client losing the 201 response and retrying the same intended command.
        CommandResult replay = orders.create(request("CATALOG", 10, 0L, null), key);
        assertEquals(created, replay);
        assertEquals(1L, count("sales_order", "id", created.resourceId()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_CREATED'", Long.class, created.resourceId()));
        assertEquals(1L, usage("catalog_item_usage", "catalog_item_id", item));
        assertEquals(categoryUsesBefore + 1,
                usage("catalog_category_usage", "category_id", PRINTING));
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

    @Test void customerAndCompanyBothRequireNameAndMobile() {
        actor(employee);
        var items = request("CATALOG", 0, 0L, null).items();
        long before = count("sales_order", "created_by", employee);
        OrderCreateRequestDto missingCustomerName = new OrderCreateRequestDto("  ", "0512345678",
                null, null, "CATALOG", 0, items);
        BusinessRuleException customerName = assertThrows(BusinessRuleException.class,
                () -> orders.create(missingCustomerName, "customer-name-" + UUID.randomUUID()));
        assertEquals("BUYER_NAME_REQUIRED", customerName.code());
        OrderCreateRequestDto missingCustomerPhone = new OrderCreateRequestDto("عميل", null,
                null, null, "CATALOG", 0, items);
        BusinessRuleException customerPhone = assertThrows(BusinessRuleException.class,
                () -> orders.create(missingCustomerPhone, "customer-phone-" + UUID.randomUUID()));
        assertEquals("CUSTOMER_PHONE_REQUIRED", customerPhone.code());
        OrderCreateRequestDto missingCompanyName = new OrderCreateRequestDto(null, null,
                "300000000000003", null, "CATALOG", 0, items, "COMPANY",
                "VAT", null, "شارع الملك", "1234", "العليا", "الرياض", "12345", "SA");
        BusinessRuleException invalid = assertThrows(BusinessRuleException.class,
                () -> orders.create(missingCompanyName, "company-" + UUID.randomUUID()));
        assertEquals("BUYER_NAME_REQUIRED", invalid.code());
        OrderCreateRequestDto missingCompanyPhone = new OrderCreateRequestDto("شركة تجريبية", " ",
                "300000000000003", null, "CATALOG", 0, items, "COMPANY",
                "VAT", null, "شارع الملك", "1234", "العليا", "الرياض", "12345", "SA");
        BusinessRuleException companyPhone = assertThrows(BusinessRuleException.class,
                () -> orders.create(missingCompanyPhone, "company-phone-" + UUID.randomUUID()));
        assertEquals("CUSTOMER_PHONE_REQUIRED", companyPhone.code());
        assertEquals(before, count("sales_order", "created_by", employee));
    }

    @Test void configuredOrderSavesTheLargerDiscountForEachLine() {
        actor(employee);
        long categoryUsesBefore = usage("catalog_category_usage", "category_id", PRINTING);
        OrderCreateRequestDto input = new OrderCreateRequestDto("عميل تجريبي", "0512345678",
                null, null, "CATALOG", 5, List.of(
                configuredItem(10), configuredItem(0)));

        CommandResult created = orders.create(input, "discount-" + UUID.randomUUID());
        JsonNode body = json.readTree(created.bodyJson());

        assertEquals("230.00", body.get("totalBeforeDiscount").asText());
        assertEquals("17.25", body.get("discountAmount").asText());
        assertEquals("212.75", body.get("grossTotal").asText());
        assertEquals(5, body.get("discountPercent").asInt());
        assertEquals("11.50", body.get("lines").get(0).get("discountAmount").asText());
        assertEquals("5.75", body.get("lines").get(1).get("discountAmount").asText());
        assertEquals(List.of(10, 0), jdbc.query(
                "SELECT line_discount_pct FROM order_line WHERE order_id=? ORDER BY position",
                (row, index) -> row.getInt(1), created.resourceId()));
        assertEquals(new BigDecimal("17.25"), jdbc.queryForObject(
                "SELECT discount_amount FROM sales_order WHERE id=?", BigDecimal.class,
                created.resourceId()));
        assertEquals(2L, usage("catalog_item_usage", "catalog_item_id", item));
        assertEquals(categoryUsesBefore + 2,
                usage("catalog_category_usage", "category_id", PRINTING));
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
        assertEquals(0L, usage("catalog_item_usage", "catalog_item_id", item));
    }

    private long usage(String table, String key, UUID id) {
        return jdbc.queryForObject("SELECT COALESCE((SELECT use_count FROM " + table
                + " WHERE " + key + "=?),0)", Long.class, id);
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

    private OrderItemRequestDto configuredItem(int discount) {
        return new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null,
                new OrderLineConfiguration(1, null, null, List.of(), discount, null));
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
