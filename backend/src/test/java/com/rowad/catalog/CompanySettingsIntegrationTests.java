package com.rowad.catalog;

import com.rowad.documents.CompanySnapshotInput;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

/** Company and logo access follows the current database grant. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CompanySettingsIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SOURCE_ADDRESS = "الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢";
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CompanySettingsRepository repository;
    @Autowired private BrandAssetRepository brandAssets;
    @Autowired private CompanySettingsService production;
    @Autowired private BrandAssetService productionBrands;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private BusinessMutationInterceptor mutations;
    @Autowired private PlatformTransactionManager manager;
    private CompanySettingsService testService;
    private BrandAssetService testBrands;
    private UUID actorId;

    @BeforeEach
    void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        actorId = UUID.randomUUID();
        String username = "companytest" + actorId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مدير اختبار','test',false)",
                actorId, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='SYSTEM_MANAGER'", UUID.randomUUID(), actorId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(actorId, 0), null, List.of()));
        testService = production;
        testBrands = new BrandAssetService(brandAssets, repository, authorization,
                new CompanySettingsAccess(authorization),
                new ApprovedLogoPolicy("") {
                    @Override public void requireApproved(String variant, String sha256) {}
                }, mutations, manager);
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void sourceValuesRemainExactAndManagerCanReadAndUpdateSettings() {
        CompanySettingsService.SettingsView seeded = testService.read();
        assertEquals("شركة رواد التقدم للدعاية و الإعلان", seeded.legalName());
        assertEquals("1009047542", seeded.commercialRegistration());
        assertEquals("312329387200003", seeded.vatRegistration());
        assertEquals(SOURCE_ADDRESS, seeded.address());
        assertEquals("SAR", seeded.currency());
        assertEquals("Asia/Riyadh", seeded.timeZone());
        assertNull(seeded.phone());
        assertNull(seeded.email());
        assertNull(seeded.website());
        assertNull(seeded.logoAssetId());
        assertEquals(seeded, production.read());
        assertEquals("عنوان اختبار المدير", production.update(seeded.version(),
                input(seeded, "عنوان اختبار المدير")).address());
    }

    @Test
    void delegatedGrantAllowsCompanyAndLogoAccessAndRevocationTakesEffect() throws Exception {
        UUID delegateId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        String username = "companydelegate" + delegateId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مفوض اختبار','test',false)",
                delegateId, username, username);
        jdbc.update("INSERT INTO app_role(id,code,name_ar) VALUES (?,?,'إعدادات اختبار')",
                roleId, "COMPANY_TEST_" + roleId.toString().replace("-", "")
                        .toUpperCase(java.util.Locale.ROOT));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), delegateId, roleId);
        actAs(delegateId);
        assertThrows(AccessDeniedException.class, production::read);
        assertThrows(AccessDeniedException.class, () -> production.update(0,
                new CompanySettingsService.SettingsInput("غير مسموح", "1", "1", "عنوان",
                        null, null, null)));

        UUID grantId = UUID.randomUUID();
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",
                grantId, roleId, "settings.manage");
        assertFalse(authorization.currentActor().protectedManager());
        CompanySettingsService.SettingsView current = production.read();
        CompanySettingsService.SettingsView updated = production.update(current.version(),
                input(current, "عنوان المفوض التجريبي"));
        assertEquals("عنوان المفوض التجريبي", updated.address());
        byte[] image = png(Color.GREEN);
        UUID logoId = testBrands.uploadAndActivate("MONOGRAM", "logo.png",
                new ByteArrayInputStream(image), updated.version()).asset().id();
        assertArrayEquals(image, productionBrands.activeImage(logoId));

        jdbc.update("DELETE FROM role_permission WHERE id=?", grantId);
        assertThrows(AccessDeniedException.class, production::read);
        assertThrows(AccessDeniedException.class, () -> production.update(0,
                input(current, "غير مسموح")));
        assertThrows(AccessDeniedException.class, () -> productionBrands.activeImage(logoId));
    }

    @Test
    void approvedTestEditAffectsOnlySubsequentDocumentSnapshotInputs() throws Exception {
        CompanySettingsService.SettingsView original = testService.read();
        CompanySnapshotInput first = testService.snapshotForIssue();
        assertEquals(SOURCE_ADDRESS, first.address());
        assertThrows(UnsupportedOperationException.class,
                () -> first.asSnapshotMap().put("address", "تغيير"));
        DocumentIds old = issueTestBundle(first);

        String approvedTestAddress = "الرياض، عنوان تجريبي معتمد للإصدار التالي";
        CompanySettingsService.SettingsView changed = testService.update(original.version(),
                input(original, approvedTestAddress));
        assertEquals(original.version() + 1, changed.version());
        assertEquals(approvedTestAddress, changed.address());
        assertEquals(SOURCE_ADDRESS, first.address());
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> testService.update(original.version(), input(original, "عنوان متأخر"))).code());

        CompanySnapshotInput future = testService.snapshotForIssue();
        assertEquals(approvedTestAddress, future.address());
        assertEquals(changed.version(), future.settingsVersion());
        DocumentIds next = issueTestBundle(future);
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
        assertEquals(SOURCE_ADDRESS, documentAddress("invoice", old.invoiceId()));
        assertEquals(SOURCE_ADDRESS, documentAddress("receipt", old.receiptId()));
        assertEquals(approvedTestAddress, documentAddress("invoice", next.invoiceId()));
        assertEquals(approvedTestAddress, documentAddress("receipt", next.receiptId()));
        assertEquals(SOURCE_ADDRESS, jdbc.queryForObject(
                "SELECT snapshot_json -> 'company' ->> 'address' FROM invoice WHERE id=?",
                String.class, old.invoiceId()));
    }

    @Test
    void invalidSettingsAreRejectedWithoutChangingTheSingleton() {
        CompanySettingsService.SettingsView before = testService.read();
        assertEquals("COMPANY_REGISTRATION_INVALID", assertThrows(BusinessRuleException.class,
                () -> testService.update(before.version(), new CompanySettingsService.SettingsInput(
                        before.legalName(), "حروف", before.vatRegistration(), before.address(),
                        null, null, null))).code());
        assertEquals("COMPANY_WEBSITE_INVALID", assertThrows(BusinessRuleException.class,
                () -> testService.update(before.version(), new CompanySettingsService.SettingsInput(
                        before.legalName(), before.commercialRegistration(),
                        before.vatRegistration(), before.address(), null, null,
                        "javascript:alert(1)"))).code());
        assertEquals(before.version(), repository.current("").version());
        assertEquals(SOURCE_ADDRESS, repository.current("").address());
    }

    @Test
    void versionedPngSelectionRetainsPendingHistoricalDocumentAssets() throws Exception {
        CompanySettingsService.SettingsView initial = testService.read();
        byte[] firstImage = png(Color.BLUE);
        byte[] nextImage = png(Color.MAGENTA);
        assertThrows(AccessDeniedException.class, () -> productionBrands.uploadAndActivate(
                "FULL_COLOR", "شعار.png", new ByteArrayInputStream(firstImage), initial.version()));
        assertThrows(AccessDeniedException.class, () ->
                new ApprovedLogoPolicy("").requireApproved("FULL_COLOR", "0".repeat(64)));

        BrandAssetService.UploadResult first = testBrands.uploadAndActivate("FULL_COLOR",
                "../<شعار>.png", new ByteArrayInputStream(firstImage), initial.version());
        assertTrue(first.created());
        assertEquals(1, first.asset().version());
        assertEquals("_شعار_.png", first.asset().filename());
        assertEquals(first.asset().id(), testService.read().logoAssetId());
        assertArrayEquals(firstImage, testBrands.activeImage(first.asset().id()));
        DocumentIds old = issueTestBundle(testService.snapshotForIssue());
        jdbc.update("INSERT INTO document_job(id,invoice_id) VALUES (?,?)",
                UUID.randomUUID(), old.invoiceId());

        BrandAssetService.UploadResult replay = testBrands.uploadAndActivate("FULL_COLOR",
                "شعار.png", new ByteArrayInputStream(firstImage), initial.version());
        assertFalse(replay.created());
        assertEquals(first.asset().id(), replay.asset().id());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM brand_asset WHERE asset_code='FULL_COLOR'",
                Long.class));
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> testBrands.uploadAndActivate("FULL_COLOR", "شعار.png",
                        new ByteArrayInputStream(nextImage), initial.version())).code());

        BrandAssetService.UploadResult second = testBrands.uploadAndActivate("FULL_COLOR",
                "شعار-جديد.png", new ByteArrayInputStream(nextImage),
                first.asset().companySettingsVersion());
        assertTrue(second.created());
        assertEquals(2, second.asset().version());
        assertEquals(second.asset().id(), testService.read().logoAssetId());
        assertArrayEquals(nextImage, testBrands.activeImage(second.asset().id()));
        assertEquals("LOGO_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> testBrands.activeImage(first.asset().id())).code());
        DocumentIds newer = issueTestBundle(testService.snapshotForIssue());
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
        assertEquals(first.asset().id(), documentLogo("invoice", old.invoiceId()));
        assertEquals(first.asset().id(), documentLogo("receipt", old.receiptId()));
        assertEquals(second.asset().id(), documentLogo("invoice", newer.invoiceId()));
        assertEquals(second.asset().id(), documentLogo("receipt", newer.receiptId()));
        assertNotNull(brandAssets.find(first.asset().id()));
        assertArrayEquals(firstImage, brandAssets.find(first.asset().id()).imageData());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM document_job WHERE invoice_id=? "
                + "AND state='PENDING'", Long.class, old.invoiceId()));
    }

    @Test
    void unsafePayloadsCannotBecomeBrandAssets() throws Exception {
        long version = testService.read().version();
        byte[] valid = png(Color.BLACK);
        byte[] svg = "<svg onload=\"alert(1)\"></svg>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] trailing = java.util.Arrays.copyOf(valid, valid.length + 8);
        System.arraycopy("<script>".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0,
                trailing, valid.length, 8);
        for (byte[] unsafe : List.of(svg, trailing, new byte[SafeLogoPng.MAX_BYTES + 1])) {
            assertThrows(BusinessRuleException.class, () -> testBrands.uploadAndActivate(
                    "FULL_COLOR", "logo.png", new ByteArrayInputStream(unsafe), version));
        }
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM brand_asset "
                + "WHERE asset_code='FULL_COLOR'", Long.class));
        assertEquals(version, repository.current("").version());
    }

    private CompanySettingsService.SettingsInput input(CompanySettingsService.SettingsView old,
            String address) {
        return new CompanySettingsService.SettingsInput(old.legalName(),
                old.commercialRegistration(), old.vatRegistration(), address,
                old.phone(), old.email(), old.website());
    }

    private void actAs(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private record DocumentIds(UUID invoiceId, UUID receiptId) {}

    private static byte[] png(Color color) throws Exception {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(color); graphics.fillRect(0, 0, 32, 32); }
        finally { graphics.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "PNG", output));
        return output.toByteArray();
    }

    /** Test-only surrogate until real order/invoice/payment commands exist. */
    private DocumentIds issueTestBundle(CompanySnapshotInput snapshot) throws Exception {
        UUID itemId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID invoiceId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        UUID receiptId = UUID.randomUUID();
        String json = new ObjectMapper().writeValueAsString(Map.of("company", snapshot.asSnapshotMap()));
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف اختبار الإعدادات',?,'PRODUCT','قطعة',115.00,true)", itemId, PRINTING);
        jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) "
                + "VALUES (?,nextval('order_number_seq'),?,'CATALOG',0,115.00,0.00,100.00,15.00,115.00)",
                orderId, actorId);
        jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,"
                + "unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,"
                + "quantity,vat_rate_pct,gross_before_discount,discount_amount,net_amount,"
                + "vat_amount,gross_after_discount) VALUES (?,?,?,?,?,'PRINTING','الطباعة',"
                + "'PRODUCT','صنف اختبار الإعدادات','قطعة',115.00,115.00,1.000,15,115.00,"
                + "0.00,100.00,15.00,115.00)", UUID.randomUUID(), orderId, 1, itemId, PRINTING);
        jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                + "snapshot_json,snapshot_html,template_version,logo_asset_id,logo_version) VALUES "
                + "(?,?,nextval('invoice_number_seq'),?,CURRENT_TIMESTAMP,?::jsonb,'<p>اختبار</p>','v1',?,?)",
                invoiceId, orderId, actorId, json, snapshot.logoAssetId(), snapshot.logoVersion());
        jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                invoiceId, orderId);
        jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,"
                + "vat_amount,gross_amount) VALUES (?,?,?,CURRENT_TIMESTAMP,100.00,15.00,115.00)",
                paymentId, orderId, actorId);
        jdbc.update("INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,"
                + "issued_by,issued_at,snapshot_json,snapshot_html,template_version,logo_asset_id,"
                + "logo_version) VALUES "
                + "(?,?,?,?,nextval('receipt_number_seq'),?,CURRENT_TIMESTAMP,?::jsonb,"
                + "'<p>اختبار</p>','v1',?,?)", receiptId, paymentId, orderId, invoiceId,
                actorId, json, snapshot.logoAssetId(), snapshot.logoVersion());
        jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?", orderId);
        return new DocumentIds(invoiceId, receiptId);
    }

    private String documentAddress(String table, UUID id) {
        if (!List.of("invoice", "receipt").contains(table)) throw new IllegalArgumentException();
        return jdbc.queryForObject("SELECT snapshot_json -> 'company' ->> 'address' FROM "
                + table + " WHERE id=?", String.class, id);
    }

    private UUID documentLogo(String table, UUID id) {
        if (!List.of("invoice", "receipt").contains(table)) throw new IllegalArgumentException();
        return jdbc.queryForObject("SELECT logo_asset_id FROM " + table + " WHERE id=?",
                UUID.class, id);
    }
}
