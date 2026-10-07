package com.rowad.orders;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.documents.InvoiceService;
import com.rowad.operations.BusinessRuleException;
import com.rowad.payments.PaymentService;
import com.rowad.payments.RefundService;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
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

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderReviewIntegrationTests {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService orderQueries;
    @Autowired private OrderReviewService reviews;
    @Autowired private InvoiceService invoices;
    @Autowired private PaymentService payments;
    @Autowired private RefundService refunds;
    @Autowired private AuthorizationPolicy authorization;
    private UUID employee;
    private UUID manager;
    private UUID cashier;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        employee = user("EMPLOYEE");
        manager = user("SYSTEM_MANAGER");
        cashier = user("CASHIER");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف مراجعة تجريبي',?,'PRODUCT','قطعة',115.00,true)",
                item, UUID.fromString("00000000-0000-4000-8000-000000000001"));
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void managerReviewsAndReflagsManualOrderWithVersionedHistory() {
        actor(employee);
        UUID orderId = orders.create(request("MANUAL", "80.00"),
                "review-" + UUID.randomUUID()).resourceId();
        assertEquals("PENDING", jdbc.queryForObject("SELECT review_status FROM sales_order "
                + "WHERE id=?", String.class, orderId));

        actor(cashier);
        assertFalse(authorization.currentActor().has("orders.review"));
        assertThrows(AccessDeniedException.class, () -> reviews.list("OPEN", 0, 20));

        actor(manager);
        assertTrue(authorization.currentActor().has("orders.review"));
        assertTrue(reviews.list("OPEN", 0, 100).items().stream()
                .anyMatch(row -> row.id().equals(orderId)));
        OrderReviewService.Detail pending = reviews.detail(orderId);
        assertEquals(1, pending.manualLines().size());
        assertEquals("80.00", pending.manualLines().getFirst().appliedUnitGross().value().toPlainString());

        OrderReviewService.Detail investigating = reviews.decide(orderId,
                pending.order().reviewVersion(), new OrderReviewService.Decision(
                        "INVESTIGATE", "تحقق من سبب خفض السعر"));
        assertEquals("INVESTIGATING", investigating.order().reviewStatus());
        assertEquals("تحقق من سبب خفض السعر", investigating.order().reviewNote());
        assertEquals(1, investigating.history().size());
        BusinessRuleException stale = assertThrows(BusinessRuleException.class,
                () -> reviews.decide(orderId, pending.order().reviewVersion(),
                        new OrderReviewService.Decision("ACCEPT", null)));
        assertEquals("REVIEW_ORDER_CHANGED", stale.code());

        OrderReviewService.Detail accepted = reviews.decide(orderId,
                investigating.order().reviewVersion(), new OrderReviewService.Decision(
                        "ACCEPT", "تم التحقق"));
        assertEquals("ACCEPTED", accepted.order().reviewStatus());
        assertTrue(accepted.order().reviewedAt() != null);
        assertEquals(2, accepted.history().size());
        assertTrue(reviews.list("ACCEPTED", 0, 100).items().stream()
                .anyMatch(row -> row.id().equals(orderId)));
        assertFalse(reviews.list("OPEN", 0, 100).items().stream()
                .anyMatch(row -> row.id().equals(orderId)));
        assertTrue(jdbc.queryForObject("SELECT manual_review_required FROM sales_order "
                + "WHERE id=?", Boolean.class, orderId));

        OrderReviewService.Detail reopened = reviews.decide(orderId,
                accepted.order().reviewVersion(), new OrderReviewService.Decision(
                        "INVESTIGATE", "ظهرت معلومات جديدة"));
        assertEquals("INVESTIGATING", reopened.order().reviewStatus());
        assertEquals(3, reopened.history().size());
        assertEquals(3L, jdbc.queryForObject("SELECT count(*) FROM order_review_event "
                + "WHERE order_id=?", Long.class, orderId));
    }

    @Test void invoicePaymentAndRefundDoNotInvalidateTheManualPriceReviewSnapshot() {
        actor(employee);
        UUID orderId = orders.create(request("MANUAL", "80.00"),
                "review-paid-" + UUID.randomUUID()).resourceId();
        actor(manager);
        OrderReviewService.Detail beforeIssue = reviews.detail(orderId);

        actor(cashier);
        invoices.issue(orderId, "review-invoice-" + UUID.randomUUID());
        actor(manager);
        OrderReviewService.Detail afterIssue = reviews.detail(orderId);
        assertTrue(afterIssue.order().invoiceIssued());
        assertEquals(beforeIssue.order().reviewVersion(),
                afterIssue.order().reviewVersion());
        OrderReviewService.Detail accepted = reviews.decide(orderId,
                beforeIssue.order().reviewVersion(),
                new OrderReviewService.Decision("ACCEPT", "تم التحقق بعد الفاتورة"));
        assertEquals("ACCEPTED", accepted.order().reviewStatus());
        assertEquals(afterIssue.order().version() + 1,
                accepted.history().getFirst().orderVersion());

        actor(cashier);
        payments.confirm(orderId, "review-payment-" + UUID.randomUUID());
        actor(manager);
        OrderReviewService.Detail afterPayment = reviews.detail(orderId);
        assertEquals("PAID", afterPayment.order().financialStatus());
        assertEquals(accepted.order().reviewVersion(), afterPayment.order().reviewVersion());
        OrderReviewService.Detail investigating = reviews.decide(orderId,
                accepted.order().reviewVersion(),
                new OrderReviewService.Decision("INVESTIGATE", "معلومة جديدة بعد السداد"));
        assertEquals("INVESTIGATING", investigating.order().reviewStatus());

        refunds.confirm(orderId, "تسوية اختبارية", "review-refund-" + UUID.randomUUID());
        OrderReviewService.Detail afterRefund = reviews.detail(orderId);
        assertEquals("REFUNDED", afterRefund.order().financialStatus());
        assertEquals(investigating.order().reviewVersion(),
                afterRefund.order().reviewVersion());
        OrderReviewService.Detail acceptedAfterRefund = reviews.decide(orderId,
                investigating.order().reviewVersion(),
                new OrderReviewService.Decision("ACCEPT", "تم التحقق بعد الاسترداد"));
        assertEquals("ACCEPTED", acceptedAfterRefund.order().reviewStatus());
        assertEquals(afterRefund.order().version() + 1,
                acceptedAfterRefund.history().getFirst().orderVersion());
    }

    @Test void catalogueDiscountDoesNotEnterReviewQueueAndInvestigationNeedsReason() {
        actor(employee);
        UUID catalogOrder = orders.create(request("CATALOG", null),
                "review-catalog-" + UUID.randomUUID()).resourceId();
        UUID manualOrder = orders.create(request("MANUAL", "115.00"),
                "review-same-price-" + UUID.randomUUID()).resourceId();
        actor(manager);
        assertEquals("NONE", jdbc.queryForObject("SELECT review_status FROM sales_order "
                + "WHERE id=?", String.class, catalogOrder));
        assertEquals("PENDING", reviews.detail(manualOrder).order().reviewStatus());
        assertThrows(BusinessRuleException.class, () -> reviews.detail(catalogOrder));
        assertEquals("REVIEW_NOTE_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> reviews.decide(manualOrder, 0,
                        new OrderReviewService.Decision("INVESTIGATE", " "))).code());
    }

    @Test void editingReviewedDraftRestartsReviewWithoutErasingDecisionHistory() {
        actor(employee);
        UUID orderId = orders.create(request("MANUAL", "80.00"),
                "review-reset-" + UUID.randomUUID()).resourceId();
        UUID lineId = orderQueries.detail(orderId).lines().getFirst().id();
        actor(manager);
        OrderReviewService.Detail accepted = reviews.decide(orderId, 0,
                new OrderReviewService.Decision("ACCEPT", "تم التحقق"));
        actor(employee);
        orders.update(orderId, 1, new OrderUpdateRequest("عميل مراجعة", "0512345678",
                null, null, "MANUAL", 0, List.of(new OrderUpdateRequest.Line(
                lineId, item, null, new QuantityAmount(new BigDecimal("1.000")),
                null, new MoneyAmount(new BigDecimal("75.00")), false))));
        actor(manager);
        OrderReviewService.Detail pending = reviews.detail(orderId);
        assertEquals("PENDING", pending.order().reviewStatus());
        assertEquals(accepted.order().reviewVersion() + 1, pending.order().reviewVersion());
        assertEquals("REVIEW_ORDER_CHANGED", assertThrows(BusinessRuleException.class,
                () -> reviews.decide(orderId, accepted.order().reviewVersion(),
                        new OrderReviewService.Decision("ACCEPT", null))).code());
        assertEquals(2, pending.history().size());
        assertEquals("RESET", pending.history().getFirst().action());
        assertEquals("ACCEPT", pending.history().getLast().action());
        assertEquals("75.00", pending.manualLines().getFirst().appliedUnitGross().asJson());
    }

    private OrderCreateRequestDto request(String mode, String manual) {
        return new OrderCreateRequestDto("عميل مراجعة", "0512345678", null, null,
                mode, 0, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null,
                manual == null ? null : new MoneyAmount(new BigDecimal(manual)))));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String name = "review" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم مراجعة','test',false)",
                id, name, name);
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
