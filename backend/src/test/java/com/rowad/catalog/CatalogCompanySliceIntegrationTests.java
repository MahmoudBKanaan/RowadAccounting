package com.rowad.catalog;

import com.rowad.documents.CompanySnapshotInput;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderLineSnapshotService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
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

/** Test-only admin gate; this fixture does not settle owner decision 00.02. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CatalogCompanySliceIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID P001 = UUID.fromString("00000000-0000-4000-8400-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CatalogRepository catalogRepo;
    @Autowired private CompanySettingsRepository companyRepo;
    @Autowired private BrandAssetRepository brandRepo;
    @Autowired private CatalogService productionCatalog;
    @Autowired private CompanySettingsService productionCompany;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private OrderLineSnapshotService snapshots;
    @Autowired private BusinessMutationInterceptor mutations;
    @Autowired private PlatformTransactionManager transactionManager;
    private CatalogService testCatalog;
    private CompanySettingsService testCompany;
    private BrandAssetService testBrands;
    private UUID managerId;
    private UUID employeeId;

    @BeforeEach
    void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        managerId = user("TEST-ONLY مدير", "SYSTEM_MANAGER");
        employeeId = user("TEST-ONLY موظف", "EMPLOYEE");
        CatalogManageAccess catalogGate = new CatalogManageAccess() {
            @Override public void requireManage() { requireTestManager("catalog.manage"); }
        };
        CompanySettingsAccess companyGate = new CompanySettingsAccess() {
            @Override public void requireManage() { requireTestManager("settings.manage"); }
        };
        testCatalog = new CatalogService(catalogRepo, authorization, catalogGate,
                mutations, transactionManager);
        testCompany = new CompanySettingsService(companyRepo, authorization, companyGate,
                mutations, transactionManager);
        testBrands = new BrandAssetService(brandRepo, companyRepo, authorization,
                companyGate, new ApprovedLogoPolicy("") {
                    @Override public void requireApproved(String variant, String sha256) {
                        if (!"MONOGRAM".equals(variant)) throw new AccessDeniedException("TEST-ONLY");
                    }
                }, mutations, transactionManager);
        actAs(managerId);
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void testOnlyManagerConfiguresCompanyAndItemForEmployeeThenRetiresIt() throws Exception {
        assertThrows(AccessDeniedException.class, productionCompany::read);
        assertThrows(AccessDeniedException.class,
                () -> productionCatalog.list(0, 25, null, "all"));
        CompanySnapshotInput originalCompany = testCompany.snapshotForIssue();
        var initial = testCompany.read();
        var configured = testCompany.update(initial.version(), new CompanySettingsService.SettingsInput(
                "شركة رواد للاختبار فقط", initial.commercialRegistration(),
                initial.vatRegistration(), initial.address(), null,
                "test-only@example.invalid", null));
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> testCompany.update(initial.version(), new CompanySettingsService.SettingsInput(
                        initial.legalName(), initial.commercialRegistration(),
                        initial.vatRegistration(), initial.address(), null, null, null))).code());
        byte[] testLogo = png();
        var selected = testBrands.uploadAndActivate("MONOGRAM", "TEST-ONLY-logo.png",
                new ByteArrayInputStream(testLogo), configured.version());
        CompanySnapshotInput futureCompany = testCompany.snapshotForIssue();
        assertEquals("شركة رواد التقدم للدعاية و الإعلان", originalCompany.legalName());
        assertNull(originalCompany.logoAssetId());
        assertEquals("شركة رواد للاختبار فقط", futureCompany.legalName());
        assertEquals(selected.asset().id(), futureCompany.logoAssetId());

        var seed = catalogRepo.find(P001, false);
        assertNull(seed.grossPrice());
        assertFalse(seed.active());
        var active = testCatalog.update(P001, seed.version(), new CatalogService.ItemInput(
                seed.nameAr(), PRINTING, "PRODUCT", seed.unit(), new BigDecimal("17.25"), true));
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> testCatalog.update(P001, seed.version(), new CatalogService.ItemInput(
                        seed.nameAr(), PRINTING, "PRODUCT", seed.unit(),
                        new BigDecimal("18.25"), true))).code());

        actAs(employeeId);
        assertThrows(AccessDeniedException.class, testCompany::read);
        assertThrows(AccessDeniedException.class,
                () -> testCatalog.retireOrDelete(P001, active.version()));
        assertEquals(P001, productionCatalog.list(0, 25, seed.nameAr(), "active")
                .items().getFirst().id());
        var captured = snapshots.captureForNewLine(P001, active.version(),
                new BigDecimal("17.25"));
        assertEquals(seed.nameAr(), captured.nameAr());
        assertEquals(new BigDecimal("17.25"), captured.catalogPriceGross());

        actAs(managerId);
        testCatalog.retireOrDelete(P001, active.version());
        assertNotNull(catalogRepo.find(P001, false));
        assertFalse(catalogRepo.find(P001, false).active());
        actAs(employeeId);
        assertTrue(productionCatalog.list(0, 25, seed.nameAr(), "active").items().isEmpty());
        assertEquals("CATALOG_ITEM_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> snapshots.captureForNewLine(P001, active.version(),
                        new BigDecimal("17.25"))).code());
        assertEquals(seed.nameAr(), captured.nameAr());
        assertEquals(new BigDecimal("17.25"), captured.catalogPriceGross());
    }

    @Test
    void unusedCustomFixtureCanBeDeletedWithoutRemovingHistory() {
        var custom = testCatalog.create(new CatalogService.ItemInput("TEST-ONLY صنف مؤقت",
                PRINTING, "PRODUCT", "قطعة", new BigDecimal("1.25"), true));
        testCatalog.retireOrDelete(custom.id(), custom.version());
        assertNull(catalogRepo.find(custom.id(), false));
        assertNotNull(catalogRepo.find(P001, false));
    }

    private UUID user(String display, String role) {
        UUID id = UUID.randomUUID();
        String username = "slice_test_" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?,'test',false)",
                id, username, username, display);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void requireTestManager(String permission) {
        var actor = authorization.currentActor();
        if (!actor.protectedManager() || !actor.has(permission)) {
            throw new AccessDeniedException("TEST-ONLY manager gate");
        }
    }

    private void actAs(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(Color.BLUE); graphics.fillRect(0, 0, 32, 32); }
        finally { graphics.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "PNG", output));
        return output.toByteArray();
    }
}
