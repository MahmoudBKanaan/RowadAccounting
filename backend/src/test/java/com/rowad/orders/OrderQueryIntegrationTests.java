package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.testing.DisposableDatabaseGuard;
import java.util.List;
import java.util.Map;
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
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderQueryIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderQueryService queries;
    @Autowired private ObjectMapper json;
    private UUID employee;
    private UUID otherEmployee;
    private UUID cashier;
    private UUID manager;
    private UUID technician;
    private UUID item;
    private UUID otherItem;
    private UUID ownIssued;
    private UUID ownPending;
    private UUID someoneElses;
    private String issuedNumber;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        employee = user("EMPLOYEE");
        otherEmployee = user("EMPLOYEE");
        cashier = user("CASHIER");
        manager = user("SYSTEM_MANAGER");
        technician = user("TECHNICIAN");
        item = catalog("اسم كتالوج قديم");
        otherItem = catalog("صنف ثانٍ");
        ownIssued = order(employee, "عميل الأول", "0512345678", "2026-01-01T00:00:00Z",
                item, 2);
        ownPending = order(employee, "عميل الثاني", "0555555555", "2026-01-02T00:00:00Z",
                otherItem, 1);
        someoneElses = order(otherEmployee, "عميل الغير", "0599999999",
                "2026-01-01T12:00:00Z", item, 1);
        issuedNumber = String.format("%08d", jdbc.queryForObject(
                "SELECT number_value FROM sales_order WHERE id=?", Long.class, ownIssued));
        UUID invoice = UUID.randomUUID();
        jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                + "nextval('invoice_number_seq'),?,'2026-01-03T00:00:00Z',"
                + "CAST('{}' AS jsonb),'لقطة اختبار','test-v1')",
                invoice, ownIssued, cashier);
        jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                invoice, ownIssued);
        UUID payment = UUID.randomUUID();
        jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,"
                + "'2026-01-04T00:00:00Z',200.00,30.00,230.00)",
                payment, ownIssued, cashier);
        jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?",
                ownIssued);
        jdbc.update("UPDATE catalog_item SET name_ar='اسم كتالوج حديث',gross_price=999.00,"
                + "version=version+1 WHERE id=?", item);
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void ownListAndDirectDetailNeverRevealAnotherCreatorsOrder() {
        actor(employee);
        var own = queries.list(filter(Map.of()));
        assertEquals(2, own.totalElements());
        assertEquals(2, own.items().size());
        assertTrue(own.items().stream().allMatch(row -> row.createdBy().equals(employee)));
        var issued = queries.detail(ownIssued);
        assertEquals("PAID", issued.status());
        assertTrue(issued.invoiceIssued());
        assertNotNull(issued.invoice());
        assertEquals(cashier, issued.invoice().issuedBy());
        assertNotNull(issued.payment());
        assertEquals(cashier, issued.payment().confirmedBy());
        assertNull(issued.refund());
        assertEquals(2, issued.lines().size());
        assertEquals("اسم كتالوج قديم", issued.lines().getFirst().nameAr());
        assertEquals("115.00", issued.lines().getFirst().catalogUnitGross().asJson());
        assertEquals("230.00", issued.grossTotal().asJson());
        assertEquals("200.00", issued.netAmount().asJson());
        assertEquals("30.00", issued.vatAmount().asJson());
        assertEquals(2L, issued.version());
        assertFalse(issued.availableActions().getFirst().permitted());
        assertEquals("عميل الأول", issued.customerName());
        String serialized = json.writeValueAsString(issued);
        assertTrue(serialized.contains("\"number\":\"" + issuedNumber + "\""));
        assertTrue(serialized.contains("\"grossTotal\":\"230.00\""));
        assertFalse(serialized.contains("اسم كتالوج حديث"));

        BusinessRuleException hidden = assertThrows(BusinessRuleException.class,
                () -> queries.detail(someoneElses));
        BusinessRuleException missing = assertThrows(BusinessRuleException.class,
                () -> queries.detail(UUID.randomUUID()));
        assertEquals(404, hidden.status().value());
        assertEquals(missing.code(), hidden.code());
        assertEquals(missing.getMessage(), hidden.getMessage());
        assertEquals(0, queries.list(filter(Map.of("creatorId", otherEmployee.toString())))
                .totalElements());
        assertEquals(0, queries.list(filter(Map.of("search", "عميل الغير")))
                .totalElements());
    }

    @Test void cashierAndManagerSeeAllWhileTechnicianSeesNoFinancialRows() {
        for (UUID allReader : List.of(cashier, manager)) {
            actor(allReader);
            assertTrue(queries.list(filter(Map.of("search", "عميل")))
                    .totalElements() >= 3);
            assertEquals(someoneElses, queries.detail(someoneElses).id());
            assertEquals(1, queries.list(filter(Map.of("creatorId", otherEmployee.toString(),
                    "createdFrom", "2026-01-01T00:00:00Z",
                    "createdTo", "2026-01-03T00:00:00Z"))).totalElements());
        }
        actor(technician);
        assertThrows(AccessDeniedException.class, () -> queries.list(filter(Map.of())));
        assertThrows(AccessDeniedException.class, () -> queries.detail(ownIssued));
    }

    @Test void filtersAreBoundedScopedAndDoNotMultiplyOrdersForMatchingLines() {
        actor(employee);
        assertEquals(1, queries.list(filter(Map.of("itemId", item.toString())))
                .totalElements(), "two matching lines still represent one order");
        assertEquals(1, queries.list(filter(Map.of("issueState", "ISSUED"))).totalElements());
        assertEquals(1, queries.list(filter(Map.of("issueState", "UNISSUED"))).totalElements());
        assertEquals(1, queries.list(filter(Map.of("status", "PAID"))).totalElements());
        assertEquals(1, queries.list(filter(Map.of("search", issuedNumber))).totalElements());
        assertEquals(1, queries.list(filter(Map.of("search", "عميل الأول"))).totalElements());
        assertEquals(1, queries.list(filter(Map.of("search", "٠٥١٢٣٤٥٦٧٨"))).totalElements());
        assertEquals(1, queries.list(filter(Map.of("customerPhone", "٠٥١٢٣٤٥٦٧٨")))
                .totalElements());
        assertEquals(1, queries.list(filter(Map.of("createdFrom", "2026-01-01T00:00:00Z",
                "createdTo", "2026-01-02T00:00:00Z"))).totalElements());
        var page0 = queries.list(filter(Map.of("page", "0", "size", "1", "sort", "number:asc")));
        var page1 = queries.list(filter(Map.of("page", "1", "size", "1", "sort", "number:asc")));
        assertEquals(2, page0.totalElements());
        assertEquals(2, page1.totalElements());
        assertEquals(1, page0.items().size());
        assertEquals(1, page1.items().size());
        assertNotEquals(page0.items().getFirst().id(), page1.items().getFirst().id());
        assertEquals(0, queries.list(filter(Map.of("page", "2", "size", "1")))
                .items().size());
        assertEquals(100, queries.list(filter(Map.of("size", "100"))).size());
        assertEquals(422, assertThrows(ApiInputException.class,
                () -> filter(Map.of("issueState", "PAID"))).status().value());
        assertEquals(422, assertThrows(ApiInputException.class,
                () -> filter(Map.of("sort", "gross_total;DROP:asc"))).status().value());
    }

    private OrderListQuery filter(Map<String, String> raw) { return OrderListQuery.parse(raw); }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String name = "query" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'قارئ اختبار','test',false)",
                id, name, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private UUID catalog(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT','قطعة',115.00,true)", id, name, PRINTING);
        return id;
    }

    private UUID order(UUID creator, String customer, String phone, String createdAt,
            UUID catalogItem, int lineCount) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO sales_order(id,number_value,created_by,customer_name,"
                + "customer_phone,pricing_mode,discount_pct,total_before_discount,"
                + "discount_amount,net_amount,vat_amount,gross_total,created_at,updated_at) "
                + "VALUES (?,nextval('order_number_seq'),?,?,?,'CATALOG',0,"
                + "?,0,?,?,?,CAST(? AS timestamptz),CAST(? AS timestamptz))",
                id, creator, customer, phone, new java.math.BigDecimal(115 * lineCount),
                new java.math.BigDecimal(100 * lineCount),
                new java.math.BigDecimal(15 * lineCount),
                new java.math.BigDecimal(115 * lineCount), createdAt, createdAt);
        for (int position = 1; position <= lineCount; position++) {
            jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,"
                    + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                    + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot,"
                    + "applied_unit_price_gross,quantity,note,vat_rate_pct,gross_before_discount,"
                    + "discount_amount,net_amount,vat_amount,gross_after_discount,"
                    + "catalog_version_snapshot) VALUES (?,?,?,?,?,'PRINTING','الطباعة',"
                    + "'PRODUCT',?,'قطعة',115.00,115.00,1.000,'لقطة أصلية',15,"
                    + "115.00,0.00,100.00,15.00,115.00,0)",
                    UUID.randomUUID(), id, position, catalogItem, PRINTING,
                    catalogItem.equals(item) ? "اسم كتالوج قديم" : "صنف ثانٍ");
        }
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}
