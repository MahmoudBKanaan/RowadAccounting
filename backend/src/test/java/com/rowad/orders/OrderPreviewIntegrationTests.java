package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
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
class OrderPreviewIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderDraftResolver drafts;
    @Autowired private ObjectMapper json;
    private UUID actorId;
    private UUID itemId;

    @BeforeEach
    void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        actorId = UUID.randomUUID();
        itemId = UUID.randomUUID();
        String username = "preview" + actorId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'موظف اختبار','test',false)",
                actorId, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), actorId);
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف معاينة اختبار',?,'PRODUCT','قطعة',115.00,true)", itemId, PRINTING);
        actor();
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void repeatedPreviewsReturnExactStringsWithoutBusinessRowsOrNumberAllocation() {
        Map<String, Object> before = businessState();
        OrderPreviewRequest request = request("CATALOG", 10, 0L, "2.000", null);
        OrderDraftResolver.PreviewResponse first = drafts.preview(request);
        for (int i = 0; i < 10; i++) assertEquals(first, drafts.preview(request));
        assertEquals(before, businessState());
        assertEquals("207.00", first.grossTotal().asJson());
        assertEquals("180.00", first.netAmount().asJson());
        assertEquals("27.00", first.vatAmount().asJson());
        assertEquals("23.00", first.discountAmount().asJson());
        assertEquals(0, first.lines().getFirst().catalogVersion());
        String body = json.writeValueAsString(first);
        assertTrue(body.contains("\"grossTotal\":\"207.00\""), body);
        assertTrue(body.contains("\"quantity\":\"2.000\""), body);
        assertFalse(body.contains("createdBy"), body);
        assertFalse(body.contains("number"), body);
        assertEquals("80.00", drafts.preview(request("MANUAL", 0, 0L, "1.000", "80.00"))
                .grossTotal().asJson());
        assertEquals(before, businessState());
    }

    @Test
    void staleCatalogAndInvalidManualDiscountFailWithoutSideEffects() {
        Map<String, Object> before = businessState();
        BusinessRuleException stale = assertThrows(BusinessRuleException.class,
                () -> drafts.preview(request("CATALOG", 0, 99L, "1.000", null)));
        assertEquals("CATALOG_PRICE_CHANGED", stale.code());
        BusinessRuleException discount = assertThrows(BusinessRuleException.class,
                () -> drafts.preview(request("MANUAL", 5, 0L, "1.000", "80.00")));
        assertEquals("PRICING_DISCOUNT_INVALID", discount.code());
        assertEquals(before, businessState());
        jdbc.update("DELETE FROM user_role WHERE user_id=?", actorId);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='TECHNICIAN'", UUID.randomUUID(), actorId);
        assertThrows(AccessDeniedException.class,
                () -> drafts.preview(request("CATALOG", 0, 0L, "1.000", null)));
        assertEquals(before, businessState());
    }

    private OrderPreviewRequest request(String mode, int discount, long version,
            String quantity, String manual) {
        return new OrderPreviewRequest(null, null, mode, discount, List.of(new OrderPreviewRequest.Item(
                itemId, version, new QuantityAmount(new BigDecimal(quantity)),
                manual == null ? null : new MoneyAmount(new BigDecimal(manual)), null, false)));
    }

    private Map<String, Object> businessState() {
        Map<String, Object> state = new LinkedHashMap<>();
        for (String table : List.of("sales_order", "order_line", "invoice", "receipt",
                "order_payment", "order_refund")) {
            state.put(table, jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class));
        }
        // Sequence internals are intentionally unreadable by the application role.
        // The disposable migration owner inspects them through a separate read-only connection.
        try (var connection = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"))) {
            connection.setReadOnly(true);
            for (String sequence : List.of("order_number_seq", "invoice_number_seq",
                    "receipt_number_seq")) {
                try (var statement = connection.createStatement();
                        var rows = statement.executeQuery("SELECT last_value,is_called FROM " + sequence)) {
                    assertTrue(rows.next());
                    state.put(sequence, List.of(rows.getLong(1), rows.getBoolean(2)));
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Disposable sequence inspection failed", failure);
        }
        return state;
    }

    private void actor() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(actorId, 0), null, List.of()));
    }
}
