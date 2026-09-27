package com.rowad.catalog;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL catalog command, validation and visibility checks. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CatalogServiceIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID P001 = UUID.fromString("00000000-0000-4000-8400-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CatalogRepository repository;
    @Autowired private CatalogService productionService;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private BusinessMutationInterceptor mutations;
    @Autowired private PlatformTransactionManager manager;
    private CatalogService commandTestService;
    private UUID actorId;

    @BeforeEach
    void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        actorId = UUID.randomUUID();
        String username = "catalogtest" + actorId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'اختبار الفهرس','test',false)",
                actorId, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), actorId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(actorId, 0), null, List.of()));
        commandTestService = new CatalogService(repository, authorization,
                new CatalogManageAccess(authorization) { @Override public void requireManage() {} },
                mutations, manager);
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void seedsStayUnpricedInactiveAndEmployeeCannotManage() {
        assertEquals(30L, jdbc.queryForObject("SELECT count(*) FROM catalog_item "
                + "WHERE id::text LIKE '00000000-0000-4000-8400-%' AND NOT active "
                + "AND gross_price IS NULL", Long.class));
        assertTrue(productionService.list(0, 100, null, false).items().stream()
                .noneMatch(item -> item.id().equals(P001)));
        assertThrows(AccessDeniedException.class,
                () -> productionService.list(0, 25, null, true));
        assertThrows(AccessDeniedException.class,
                () -> productionService.create(input("مادة اختبار", "1.00", true)));
    }

    @Test
    void technicianCannotReadCatalogPricesWithoutOrderEntryAuthority() {
        jdbc.update("DELETE FROM user_role WHERE user_id=?", actorId);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='TECHNICIAN'", UUID.randomUUID(), actorId);
        assertThrows(AccessDeniedException.class,
                () -> productionService.list(0, 25, null, false));
    }

    @Test
    void managerAndDelegatedCatalogGrantCanCreateWhileEmployeeCanOnlySelectActiveItem() {
        jdbc.update("DELETE FROM user_role WHERE user_id=?", actorId);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='SYSTEM_MANAGER'", UUID.randomUUID(), actorId);
        String name = "صنف مفوض " + UUID.randomUUID();
        CatalogService.ItemView created = productionService.create(input(name, "17.25", true));
        assertEquals("17.25", created.grossPrice());
        CatalogService.ItemView updated = productionService.update(created.id(), created.version(),
                input(name, "18.50", true));
        assertEquals("18.50", updated.grossPrice());
        assertTrue(productionService.list(0, 25, name, "all").items().stream()
                .anyMatch(item -> item.id().equals(created.id())));

        jdbc.update("DELETE FROM user_role WHERE user_id=?", actorId);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), actorId);
        assertEquals(updated.id(), productionService.list(0, 25, name, "active")
                .items().getFirst().id());
        assertThrows(AccessDeniedException.class,
                () -> productionService.list(0, 25, name, "all"));
        assertThrows(AccessDeniedException.class,
                () -> productionService.create(input("غير مصرح", "1.00", true)));

        UUID roleId = UUID.randomUUID();
        jdbc.update("INSERT INTO app_role(id,code,name_ar) VALUES (?,'CATALOG_TEST','اختبار الكتالوج')",
                roleId);
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "VALUES (?,?,'catalog.manage')", UUID.randomUUID(), roleId);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), actorId, roleId);
        CatalogService.ItemView delegated = productionService.create(
                input("صنف مفوض آخر " + UUID.randomUUID(), "9.50", true));
        assertEquals("9.50", delegated.grossPrice());
        assertEquals(1, productionService.list(0, 25, delegated.nameAr(), "all")
                .totalElements());
        productionService.retireOrDelete(updated.id(), updated.version());
        assertEquals(0, productionService.list(0, 25, name, "active").totalElements());
    }

    @Test
    void validatedCreateActivateListEditAndRetireWithVersion() {
        CatalogService.ItemView draft = commandTestService.create(
                new CatalogService.ItemInput("  منتج تجريبي  ", PRINTING,
                        "PRODUCT", "قطعة", null, false));
        assertEquals("منتج تجريبي", draft.nameAr());
        assertFalse(draft.active());
        assertNull(draft.grossPrice());
        assertTrue(productionService.list(0, 25, "منتج تجريبي", false).items().isEmpty());
        assertEquals("CATALOG_PRICE_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> commandTestService.update(draft.id(), draft.version(),
                        input("منتج تجريبي", null, true))).code());
        CatalogService.ItemView active = commandTestService.update(draft.id(), draft.version(),
                input("منتج تجريبي", "12.50", true));
        assertEquals("12.50", active.grossPrice());
        assertEquals(1, productionService.list(0, 25, "منتج تجريبي", false).items().size());
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> commandTestService.update(draft.id(), draft.version(),
                        input("اسم آخر", "13.00", true))).code());
        CatalogService.ItemView edited = commandTestService.update(active.id(), active.version(),
                input("اسم معدل", "13.00", true));
        assertEquals("اسم معدل", edited.nameAr());
        assertEquals("13.00", edited.grossPrice());
        commandTestService.retireOrDelete(edited.id(), edited.version());
        assertNull(repository.find(edited.id(), false)); // Unused custom entry is safely deletable.
    }

    @Test
    void seedDeleteRetiresAndInvalidPricesCannotActivate() {
        CatalogRepository.Item seed = repository.find(P001, false);
        CatalogService.ItemView enabled = commandTestService.update(P001, seed.version(),
                input(seed.nameAr(), "100.00", true));
        assertTrue(productionService.list(0, 100, seed.nameAr(), false).items().stream()
                .anyMatch(item -> item.id().equals(P001)));
        commandTestService.retireOrDelete(P001, enabled.version());
        assertNotNull(repository.find(P001, false));
        assertFalse(repository.find(P001, false).active());
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> commandTestService.retireOrDelete(P001, enabled.version())).code());
        for (String price : List.of("0", "-1", "1.001", "1000000.01")) {
            assertEquals("CATALOG_PRICE_INVALID", assertThrows(BusinessRuleException.class,
                    () -> commandTestService.create(input("غير صالح", price, true))).code());
        }
    }

    @Test
    void categoryChoicesAndStatusFiltersUseServerCountsWithoutOpeningManagement() {
        assertTrue(productionService.categories().stream()
                .anyMatch(category -> category.id().equals(PRINTING)
                        && category.nameAr().equals("الطباعة")));
        String uniqueName = "فلتر تجريبي " + UUID.randomUUID();
        commandTestService.create(input(uniqueName, null, false));
        CatalogService.ItemView active = commandTestService.create(input(uniqueName, "7.50", true));
        assertEquals(2, commandTestService.list(0, 25, uniqueName, "all").totalElements());
        assertEquals(1, commandTestService.list(0, 25, uniqueName, "active").totalElements());
        assertEquals(1, commandTestService.list(0, 25, uniqueName, "inactive").totalElements());
        assertEquals(active.id(), commandTestService.list(0, 25, uniqueName, "active")
                .items().getFirst().id());
        assertThrows(AccessDeniedException.class,
                () -> productionService.list(0, 25, uniqueName, "inactive"));
        assertEquals("CATALOG_STATUS_INVALID", assertThrows(BusinessRuleException.class,
                () -> commandTestService.list(0, 25, uniqueName, "unknown")).code());
    }

    private static CatalogService.ItemInput input(String name, String price, boolean active) {
        return new CatalogService.ItemInput(name, PRINTING, "PRODUCT", "قطعة",
                price == null ? null : new BigDecimal(price), active);
    }
}
