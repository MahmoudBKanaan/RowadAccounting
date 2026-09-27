package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Full order lifecycle checks use committed rows, not test-transaction rollbacks. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderLifecycleITTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService queries;
    @Autowired private OrderDraftResolver drafts;
    @Autowired private OrderNumberService numbers;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ObjectMapper json;
    private UUID creator;
    private UUID firstItem;
    private UUID secondItem;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = UUID.randomUUID();
        String username = "lifecycle" + creator.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'موظف دورة اختبار','test',false)",
                creator, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), creator);
        firstItem = item("صنف أول", "115.00");
        secondItem = item("صنف ثان", "80.00");
        actor();
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void previewSavedLinesAndDatabaseTotalsReconcileWithoutTaskOrPayment() {
        var preview = drafts.preview(new OrderPreviewRequest(null, null, "CATALOG", 10,
                List.of(previewItem(firstItem, "2.000"), previewItem(secondItem, "0.500"))));
        assertEquals("243.00", preview.grossTotal().asJson());
        assertEquals("211.30", preview.netAmount().asJson());
        assertEquals("31.70", preview.vatAmount().asJson());

        var created = orders.create(new OrderCreateRequestDto("عميل دورة اختبار", "0512345678", null, null,
                "CATALOG", 10, List.of(itemRequest(firstItem, "2.000"),
                itemRequest(secondItem, "0.500"))), "lifecycle-" + UUID.randomUUID());
        JsonNode response = json.readTree(created.bodyJson());
        assertEquals("PENDING_PAYMENT", response.get("status").asText());
        assertEquals("243.00", response.get("grossTotal").asText());
        assertEquals(2, response.get("lines").size());
        assertFalse(response.has("taskId"));
        assertFalse(response.has("paymentMethod"));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM order_payment WHERE order_id=?",
                Long.class, created.resourceId()));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, created.resourceId()));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_name='sales_order' AND column_name='task_id'", Long.class));

        var saved = queries.detail(created.resourceId());
        assertEquals("عميل دورة اختبار", saved.customerName());
        assertEquals("0512345678", saved.customerPhone());
        assertEquals(preview.grossTotal(), saved.grossTotal());
        assertEquals(preview.netAmount(), saved.netAmount());
        assertEquals(preview.vatAmount(), saved.vatAmount());
        assertEquals(preview.discountAmount(), saved.discountAmount());
        for (int index = 0; index < preview.lines().size(); index++) {
            var expected = preview.lines().get(index);
            var actual = saved.lines().get(index);
            assertEquals(expected.nameAr(), actual.nameAr());
            assertEquals(expected.quantity(), actual.quantity());
            assertEquals(expected.grossAfterDiscount(), actual.grossAfterDiscount());
            assertEquals(expected.netAmount(), actual.netAmount());
            assertEquals(expected.vatAmount(), actual.vatAmount());
        }
        assertEquals(saved.grossTotal().value(), jdbc.queryForObject(
                "SELECT sum(gross_after_discount) FROM order_line WHERE order_id=?",
                BigDecimal.class, saved.id()));
        assertEquals(saved.netAmount().value(), jdbc.queryForObject(
                "SELECT sum(net_amount) FROM order_line WHERE order_id=?",
                BigDecimal.class, saved.id()));
        assertEquals(saved.vatAmount().value(), jdbc.queryForObject(
                "SELECT sum(vat_amount) FROM order_line WHERE order_id=?",
                BigDecimal.class, saved.id()));
    }

    @Test void missingCustomerDetailsAreRejectedAndPersianDigitsNormalizeAtSave() {
        assertThrows(com.rowad.operations.BusinessRuleException.class,
                () -> orders.create(new OrderCreateRequestDto("   ", "0512345678", null, null,
                        "CATALOG", 0, List.of(itemRequest(firstItem, "1.000"))),
                        "blank-name-" + UUID.randomUUID()));
        assertThrows(com.rowad.operations.BusinessRuleException.class,
                () -> orders.create(new OrderCreateRequestDto("عميل", null, null, null,
                        "CATALOG", 0, List.of(itemRequest(firstItem, "1.000"))),
                        "blank-phone-" + UUID.randomUUID()));
        var persian = orders.create(new OrderCreateRequestDto("عميل", "۰۵۱۲۳۴۵۶۷۸", null, null,
                "CATALOG", 0, List.of(itemRequest(firstItem, "1.000"))),
                "persian-" + UUID.randomUUID());
        assertEquals("0512345678", queries.detail(persian.resourceId()).customerPhone());
    }

    @Test void rollbackAndDeletedDraftLeaveNumberGapsWithoutTouchingOlderOrder() {
        AtomicLong rolledBack = new AtomicLong(-1);
        assertThrows(ForcedRollback.class, () -> transactions.executeWithoutResult(status -> {
            rolledBack.set(numbers.allocateForNewOrder());
            throw new ForcedRollback();
        }));
        var first = orders.create(simple(), "gap-a-" + UUID.randomUUID());
        long firstNumber = jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",
                Long.class, first.resourceId());
        assertTrue(firstNumber > rolledBack.get());
        orders.delete(first.resourceId(), 0);
        var later = orders.create(simple(), "gap-b-" + UUID.randomUUID());
        long laterNumber = jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",
                Long.class, later.resourceId());
        assertTrue(laterNumber > firstNumber);
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM sales_order WHERE number_value=?",
                Long.class, firstNumber));
        assertTrue(json.readTree(later.bodyJson()).get("number").asText().matches("[0-9]{8}"));
    }

    private UUID item(String name, String price) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT','قطعة',CAST(? AS numeric),true)",
                id, name, PRINTING, price);
        return id;
    }

    private OrderCreateRequestDto simple() {
        return new OrderCreateRequestDto("عميل دورة اختبار", "0512345678", null, null,
                "CATALOG", 0, List.of(itemRequest(firstItem, "1.000")));
    }

    private OrderItemRequestDto itemRequest(UUID id, String quantity) {
        return new OrderItemRequestDto(id, 0L,
                new QuantityAmount(new BigDecimal(quantity)), null, null);
    }

    private OrderPreviewRequest.Item previewItem(UUID id, String quantity) {
        return new OrderPreviewRequest.Item(id, 0L,
                new QuantityAmount(new BigDecimal(quantity)), null, null, false);
    }

    private void actor() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(creator, 0), null, List.of()));
    }

    private static final class ForcedRollback extends RuntimeException {}
}
