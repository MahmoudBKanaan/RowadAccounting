package com.rowad.documents;

import com.rowad.catalog.BrandAssetRepository;
import com.rowad.catalog.CompanySettingsRepository;
import com.rowad.catalog.CompanySettingsService;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.LocalWorkRegistry;
import com.rowad.operations.MaintenanceService;
import com.rowad.operations.MaintenancePhase;
import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.orders.OrderQueryService;
import com.rowad.orders.OrderService;
import com.rowad.payments.PaymentService;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Committed snapshots keep their exact HTML/assets when mutable source rows later change. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class DocumentSnapshotIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_document_fixture_"
            + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String baseUrl = System.getenv("ROWAD_DB_URL");
        try (Connection admin = DriverManager.getConnection(baseUrl,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
             Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String isolatedUrl = baseUrl + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> isolatedUrl);
        registry.add("spring.flyway.url", () -> isolatedUrl);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
    }

    // The Spring Session cleanup worker can outlive this test class's @AfterAll.
    // Keep the fixture schema only inside the marked disposable database;
    // test.ps1 -FreshDatabase removes that entire database on the next run.
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService queries;
    @Autowired private BrandAssetRepository assets;
    @Autowired private CompanySettingsRepository settings;
    @Autowired private CompanySettingsService companyService;
    @Autowired private InvoiceNumberService invoiceNumbers;
    @Autowired private ReceiptNumberService receiptNumbers;
    @Autowired private InvoiceSnapshotFactory invoices;
    @Autowired private ReceiptSnapshotFactory receipts;
    @Autowired private DocumentSnapshotStore snapshots;
    @Autowired private InvoiceService invoiceService;
    @Autowired private PaymentService payments;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private DocumentRenderService renderService;
    @Autowired private DocumentQueryService documentQueries;
    @Autowired private DocumentPdfController pdfController;
    @Autowired private OrderQuotationService quotations;
    @Autowired private LocalWorkRegistry localWork;
    @Autowired private MaintenanceService maintenance;
    @Autowired private TransactionTemplate transactions;
    private CompanySettingsRepository.Row original;
    private UUID creator;
    private UUID cashier;
    private UUID item;

    @Test void unpaidOrderPreparesQuotationWithoutInvoiceOrPaymentAndPaidOrderRejectsIt() {
        UUID orderId = newOrder();
        var prepared = quotations.prepare(orderId);
        assertEquals(orderId, prepared.orderId());
        assertTrue(prepared.number().matches("Q-[0-9]{8}"));
        assertTrue(prepared.html().contains("<h1>عرض سعر</h1>"));
        assertFalse(prepared.html().contains("حالة السداد"));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM order_payment WHERE order_id=?",
                Long.class, orderId));
        UUID anotherEmployee = user("EMPLOYEE", "موظف بلا حق طباعة هذا الطلب");
        actor(anotherEmployee);
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> quotations.prepare(orderId)).code());
        actor(cashier);
        payments.confirm(orderId, "quote-paid-" + UUID.randomUUID());
        actor(creator);
        assertEquals("QUOTATION_ORDER_STATE", assertThrows(BusinessRuleException.class,
                () -> quotations.prepare(orderId)).code());
    }

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        original = settings.current("");
        creator = user("EMPLOYEE", "منشئ أصلي");
        cashier = user("CASHIER", "أمين أصلي");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف قديم',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
        actor(creator);
    }

    @AfterEach void restore() {
        if (original != null) {
            jdbc.update("UPDATE company_settings SET legal_name=?,commercial_registration=?,"
                    + "vat_registration=?,address=?,phone=?,email=?,website=?,"
                    + "active_logo_asset_id=?,active_logo_version=?,version=?,updated_at=? WHERE id=1",
                    original.legalName(), original.commercialRegistration(),
                    original.vatRegistration(), original.address(), original.phone(),
                    original.email(), original.website(), original.logoAssetId(),
                    original.logoVersion(), original.version(),
                    java.sql.Timestamp.from(original.updatedAt()));
        }
        SecurityContextHolder.clearContext();
    }

    @Test void issueCommitsOneInvoiceLockJobAndEventWithoutPayment() {
        UUID orderId = newOrder();
        actor(cashier);
        String key = "issue-" + UUID.randomUUID();
        var created = invoiceService.issue(orderId, key);
        assertEquals(201, created.statusCode());
        assertEquals(created, invoiceService.issue(orderId, key));
        var existing = invoiceService.issue(orderId, "issue-again-" + UUID.randomUUID());
        assertEquals(200, existing.statusCode());
        assertEquals(created.resourceId(), existing.resourceId());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM document_job WHERE invoice_id=? "
                + "AND state='PENDING'", Long.class, created.resourceId()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE entity_id=? "
                + "AND event_type='INVOICE_ISSUED'", Long.class, created.resourceId()));
        assertEquals("PENDING_PAYMENT", jdbc.queryForObject("SELECT status FROM sales_order "
                + "WHERE id=?", String.class, orderId));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM order_payment WHERE order_id=?",
                Long.class, orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT version FROM sales_order WHERE id=?",
                Long.class, orderId));
        assertNotNull(snapshots.loadInvoice(created.resourceId()).payload().get("order"));
        // Rendering may fail independently; the issued commercial lock remains in force.
        jdbc.update("UPDATE invoice SET render_state='FAILED',render_error_code='TEST',"
                + "render_attempts=1 WHERE id=?", created.resourceId());
        actor(creator);
        BusinessRuleException locked = assertThrows(BusinessRuleException.class,
                () -> orders.delete(orderId, 1L));
        assertEquals("ACTION_UNAVAILABLE", locked.code());
        assertEquals(created.resourceId(), invoiceService.issue(orderId,
                "creator-again-" + UUID.randomUUID()).resourceId());
    }

    @Test void simultaneousDifferentKeysIssueExactlyOneInvoice() throws Exception {
        UUID orderId = newOrder();
        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                actor(cashier);
                gate.await(10, TimeUnit.SECONDS);
                return invoiceService.issue(orderId, "race-a-" + UUID.randomUUID());
            });
            var second = pool.submit(() -> {
                actor(cashier);
                gate.await(10, TimeUnit.SECONDS);
                return invoiceService.issue(orderId, "race-b-" + UUID.randomUUID());
            });
            gate.countDown();
            var a = first.get(30, TimeUnit.SECONDS);
            var b = second.get(30, TimeUnit.SECONDS);
            assertEquals(a.resourceId(), b.resourceId());
            assertEquals(201, Math.max(a.statusCode(), b.statusCode()));
            assertEquals(200, Math.min(a.statusCode(), b.statusCode()));
        }
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
    }

    @Test void interruptedRenderClaimsRetryAndCacheSameIssuedInvoice() throws Exception {
        UUID orderId = newOrder();
        long sequenceBeforePrint = invoiceSequenceValue();
        BusinessRuleException notIssued = assertThrows(BusinessRuleException.class,
                () -> documentQueries.invoice(UUID.randomUUID()));
        assertEquals("NOT_FOUND", notIssued.code());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
        assertEquals(sequenceBeforePrint, invoiceSequenceValue());
        actor(cashier);
        UUID invoiceId = invoiceService.issue(orderId, "render-" + UUID.randomUUID()).resourceId();
        String orderGross = jdbc.queryForObject("SELECT gross_total::text FROM sales_order WHERE id=?",
                String.class, orderId);
        String orderStatus = jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",
                String.class, orderId);
        long orderVersion = jdbc.queryForObject("SELECT version FROM sales_order WHERE id=?",
                Long.class, orderId);
        BusinessRuleException pending = assertThrows(BusinessRuleException.class,
                () -> documentQueries.invoice(invoiceId));
        assertEquals("DOCUMENT_PDF_PENDING", pending.code());
        String number = jdbc.queryForObject("SELECT number FROM invoice WHERE id=?",
                String.class, invoiceId);
        String originalHtml = snapshots.loadInvoice(invoiceId).html();
        UUID originalJob = jdbc.queryForObject("SELECT id FROM document_job WHERE invoice_id=?",
                UUID.class, invoiceId);
        // This class owns a disposable schema; older fixture jobs must not win
        // the next-due queue during this particular test.
        jdbc.update("UPDATE document_job SET next_attempt_at=clock_timestamp() "
                + "+ INTERVAL '1 day' WHERE id<>? AND state IN ('PENDING','RETRY')",
                originalJob);

        DocumentRepository.Claim abandoned = documentRepository.claimNext("test-renderer");
        assertEquals(invoiceId, abandoned.documentId());
        jdbc.update("UPDATE document_job SET claimed_at=created_at, "
                + "lease_expires_at=clock_timestamp()-INTERVAL '1 microsecond' "
                + "WHERE id=?", originalJob);
        DocumentRepository.Claim reclaimed = documentRepository.claimNext("test-renderer");
        assertEquals(originalJob, reclaimed.jobId());
        assertNotEquals(abandoned.token(), reclaimed.token());
        byte[] fixturePdf = CurrentPaymentStatusPdfTest.blankPdf(1);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(fixturePdf));
        assertFalse(documentRepository.complete(abandoned, fixturePdf, checksum));
        assertFalse(documentRepository.fail(abandoned, "RENDER_FAILED"));
        assertEquals("PENDING", jdbc.queryForObject("SELECT render_state FROM invoice WHERE id=?",
                String.class, invoiceId));

        assertTrue(documentRepository.fail(reclaimed, "RENDER_FAILED"));
        BusinessRuleException failed = assertThrows(BusinessRuleException.class,
                () -> documentQueries.invoice(invoiceId));
        assertEquals("DOCUMENT_PDF_FAILED", failed.code());
        assertEquals(DocumentRenderService.FAILED_MESSAGE, failed.getMessage());
        assertEquals("RETRY", jdbc.queryForObject("SELECT state FROM document_job WHERE id=?",
                String.class, originalJob));
        var progress = renderService.status(DocumentRepository.Kind.INVOICE, invoiceId);
        assertEquals(DocumentRenderService.FAILED_MESSAGE, progress.message());
        assertEquals(2, progress.attempts());
        assertFalse(progress.canRetry()); // automatic backoff is still active
        for (int attempt = 3; attempt <= DocumentRepository.MAX_AUTOMATIC_ATTEMPTS; attempt++) {
            jdbc.update("UPDATE document_job SET next_attempt_at=clock_timestamp() "
                    + "- INTERVAL '1 second' WHERE id=?", originalJob);
            DocumentRepository.Claim due = documentRepository.claimNext("test-renderer");
            assertEquals(attempt, due.attempts());
            assertTrue(documentRepository.fail(due, "RENDER_FAILED"));
        }
        assertEquals("FAILED", renderService.status(DocumentRepository.Kind.INVOICE, invoiceId)
                .jobState());
        assertTrue(renderService.status(DocumentRepository.Kind.INVOICE, invoiceId).canRetry());
        actor(creator);
        assertThrows(BusinessRuleException.class, () -> orders.delete(orderId, 1L));
        actor(cashier);
        assertEquals("PENDING", renderService.retry(DocumentRepository.Kind.INVOICE, invoiceId)
                .jobState());
        assertEquals("PENDING", renderService.retry(DocumentRepository.Kind.INVOICE, invoiceId)
                .jobState()); // response-loss repeat has no new job or attempt
        assertEquals(originalJob, jdbc.queryForObject("SELECT id FROM document_job WHERE invoice_id=?",
                UUID.class, invoiceId));

        DocumentRepository.Claim retried = documentRepository.claimNext("test-renderer");
        assertEquals(1, retried.attempts());
        assertTrue(documentRepository.complete(retried, fixturePdf, checksum));
        assertEquals("SUCCEEDED", renderService.status(DocumentRepository.Kind.INVOICE, invoiceId)
                .jobState());
        assertArrayEquals(fixturePdf, jdbc.queryForObject("SELECT pdf_bytes FROM invoice WHERE id=?",
                byte[].class, invoiceId));
        assertEquals(checksum, jdbc.queryForObject("SELECT pdf_sha256 FROM invoice WHERE id=?",
                String.class, invoiceId));
        assertArrayEquals(fixturePdf, documentQueries.invoice(invoiceId).bytes());
        assertArrayEquals(fixturePdf, documentQueries.invoice(invoiceId).bytes());
        assertEquals("PENDING_PAYMENT", documentQueries.invoice(invoiceId).paymentStatus());
        var httpPdf = pdfController.invoice(invoiceId);
        assertEquals("application/pdf", httpPdf.getHeaders().getContentType().toString());
        assertEquals("no-store", httpPdf.getHeaders().getCacheControl());
        assertTrue(httpPdf.getHeaders().getFirst("Content-Disposition").contains(number + ".pdf"));
        assertFalse(Arrays.equals(fixturePdf, httpPdf.getBody()));
        assertEquals(httpPdf.getBody().length, httpPdf.getHeaders().getContentLength());
        assertEquals(number, jdbc.queryForObject("SELECT number FROM invoice WHERE id=?",
                String.class, invoiceId));
        assertEquals(originalHtml, snapshots.loadInvoice(invoiceId).html());
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE invoice SET pdf_bytes=? WHERE id=?", fixturePdf, invoiceId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
        assertEquals(orderGross, jdbc.queryForObject(
                "SELECT gross_total::text FROM sales_order WHERE id=?", String.class, orderId));
        assertEquals(orderStatus, jdbc.queryForObject(
                "SELECT status FROM sales_order WHERE id=?", String.class, orderId));
        assertEquals(orderVersion, jdbc.queryForObject(
                "SELECT version FROM sales_order WHERE id=?", Long.class, orderId));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT count(*) FROM order_payment WHERE order_id=?", Long.class, orderId));
        assertEquals(invoiceId, invoiceService.issue(orderId,
                "render-again-" + UUID.randomUUID()).resourceId());
        UUID differentEmployee = user("EMPLOYEE", "موظف بلا ملكية");
        actor(differentEmployee);
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> documentQueries.invoice(invoiceId)).code());
        UUID technician = user("TECHNICIAN", "فني بلا مستندات");
        actor(technician);
        assertThrows(AccessDeniedException.class, () -> documentQueries.invoice(invoiceId));
        actor(cashier);
        assertThrows(BusinessRuleException.class,
                () -> renderService.retry(DocumentRepository.Kind.INVOICE, invoiceId));
        payments.confirm(orderId, "print-status-" + UUID.randomUUID());
        assertEquals("PAID", documentQueries.invoice(invoiceId).paymentStatus());
        assertFalse(Arrays.equals(httpPdf.getBody(), pdfController.invoice(invoiceId).getBody()));
        assertArrayEquals(fixturePdf, jdbc.queryForObject("SELECT pdf_bytes FROM invoice WHERE id=?",
                byte[].class, invoiceId));
    }

    @Test void receiptRenderCachePersistsWithoutChangingPaymentOrSnapshot() throws Exception {
        UUID orderId = newOrder();
        OrderDocumentInput saved = orderInput(queries.detail(orderId));
        UUID paymentId = UUID.randomUUID();
        UUID receiptId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        Instant paidAt = Instant.now().minusSeconds(1);
        transactions.executeWithoutResult(ignored -> {
            CompanySnapshotInput source = companyService.snapshotForIssue();
            LogoSnapshotInput logo = selectedLogo(source);
            long value = receiptNumbers.allocateForNewReceipt();
            String number = "R-" + String.format(Locale.ROOT, "%08d", value);
            jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                    + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,?,?,?)",
                    paymentId, orderId, cashier, java.sql.Timestamp.from(paidAt),
                    saved.netAmount().value(), saved.vatAmount().value(),
                    saved.grossTotal().value());
            jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?",
                    orderId);
            DocumentSnapshot snapshot = receipts.create(new ReceiptSnapshotFactory.Input(
                    source, saved, logo, paymentId, cashier, "أمين أصلي", number, paidAt,
                    null, null, saved.netAmount(), saved.vatAmount(), saved.grossTotal()));
            snapshots.insertReceipt(receiptId, paymentId, orderId, null, value,
                    cashier, paidAt, snapshot);
            jdbc.update("INSERT INTO document_job(id,receipt_id) VALUES (?,?)", jobId, receiptId);
        });
        String originalHtml = snapshots.loadReceipt(receiptId).html();
        String originalNumber = jdbc.queryForObject("SELECT number FROM receipt WHERE id=?",
                String.class, receiptId);
        jdbc.update("UPDATE document_job SET next_attempt_at=clock_timestamp() "
                + "+ INTERVAL '1 day' WHERE id<>? AND state IN ('PENDING','RETRY')", jobId);
        DocumentRepository.Claim claim = documentRepository.claimNext("test-renderer");
        assertEquals(DocumentRepository.Kind.RECEIPT, claim.kind());
        assertEquals(receiptId, claim.documentId());
        assertEquals("DOCUMENT_PDF_PENDING", assertThrows(BusinessRuleException.class,
                () -> documentQueries.receipt(receiptId)).code());
        byte[] pdf = CurrentPaymentStatusPdfTest.blankPdf(1);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(pdf));
        assertTrue(documentRepository.complete(claim, pdf, checksum));
        actor(creator);
        assertEquals("READY", renderService.status(DocumentRepository.Kind.RECEIPT,
                receiptId).renderState());
        long versionBeforePrint = jdbc.queryForObject(
                "SELECT version FROM sales_order WHERE id=?", Long.class, orderId);
        assertArrayEquals(pdf, documentQueries.receipt(receiptId).bytes());
        assertEquals("PAID", documentQueries.receipt(receiptId).paymentStatus());
        byte[] paidPrint = pdfController.receipt(receiptId).getBody();
        assertFalse(Arrays.equals(pdf, paidPrint));
        assertFalse(Arrays.equals(pdf, pdfController.receipt(receiptId).getBody()));
        UUID other = user("EMPLOYEE", "موظف مختلف");
        actor(other);
        assertThrows(BusinessRuleException.class,
                () -> renderService.status(DocumentRepository.Kind.RECEIPT, receiptId));
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> documentQueries.receipt(receiptId)).code());
        assertArrayEquals(pdf, jdbc.queryForObject("SELECT pdf_bytes FROM receipt WHERE id=?",
                byte[].class, receiptId));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE receipt SET pdf_bytes=? WHERE id=?", pdf, receiptId));
        assertEquals(originalHtml, snapshots.loadReceipt(receiptId).html());
        assertEquals(originalNumber, jdbc.queryForObject("SELECT number FROM receipt WHERE id=?",
                String.class, receiptId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM order_payment WHERE id=?",
                Long.class, paymentId));
        assertEquals("PAID", jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",
                String.class, orderId));
        assertEquals(versionBeforePrint, jdbc.queryForObject(
                "SELECT version FROM sales_order WHERE id=?", Long.class, orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM receipt WHERE order_id=?",
                Long.class, orderId));
        assertEquals(saved.grossTotal().value(), jdbc.queryForObject(
                "SELECT gross_amount FROM order_payment WHERE id=?", BigDecimal.class, paymentId));
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,"
                    + "refunded_at,net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,?,?,?,?)",
                    UUID.randomUUID(), orderId, paymentId, cashier,
                    java.sql.Timestamp.from(Instant.now()), saved.netAmount().value(),
                    saved.vatAmount().value(), saved.grossTotal().value());
            jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id=?",
                    orderId);
        });
        actor(creator);
        assertEquals("REFUNDED", documentQueries.receipt(receiptId).paymentStatus());
        assertFalse(Arrays.equals(paidPrint, pdfController.receipt(receiptId).getBody()));
        assertArrayEquals(pdf, jdbc.queryForObject("SELECT pdf_bytes FROM receipt WHERE id=?",
                byte[].class, receiptId));
    }

    @Test void workerUsesRetainedSnapshotAndPersistsOneCache() throws Exception {
        UUID orderId = newOrder();
        actor(cashier);
        UUID invoiceId = invoiceService.issue(orderId, "worker-" + UUID.randomUUID()).resourceId();
        UUID jobId = jdbc.queryForObject("SELECT id FROM document_job WHERE invoice_id=?",
                UUID.class, invoiceId);
        jdbc.update("UPDATE document_job SET next_attempt_at=clock_timestamp() "
                + "+ INTERVAL '1 day' WHERE id<>? AND state IN ('PENDING','RETRY')", jobId);
        byte[] pdf = "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(pdf));
        DocumentPdfRenderer fake = mock(DocumentPdfRenderer.class);
        when(fake.isConfigured()).thenReturn(true);
        when(fake.render(eq(invoiceId), any(DocumentSnapshot.class))).thenAnswer(call -> {
            DocumentSnapshot retained = call.getArgument(1);
            assertEquals(snapshots.loadInvoice(invoiceId).html(), retained.html());
            return new LocalPdfRenderer.Result(invoiceId, retained.templateVersion(), pdf, checksum);
        });
        DocumentJobWorker worker = new DocumentJobWorker(documentRepository, snapshots,
                fake, localWork);
        assertTrue(worker.processOne());
        assertFalse(worker.processOne());
        verify(fake).render(eq(invoiceId), any(DocumentSnapshot.class));
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT state FROM document_job WHERE id=?",
                String.class, jobId));
        assertArrayEquals(pdf, jdbc.queryForObject("SELECT pdf_bytes FROM invoice WHERE id=?",
                byte[].class, invoiceId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
    }

    @Test void maintenanceDrainsAnActualPdfRenderBeforeSnapshotReady() throws Exception {
        UUID orderId = newOrder();
        actor(cashier);
        UUID invoiceId = invoiceService.issue(orderId, "maintenance-render-" + UUID.randomUUID())
                .resourceId();
        UUID jobId = jdbc.queryForObject("SELECT id FROM document_job WHERE invoice_id=?",
                UUID.class, invoiceId);
        jdbc.update("UPDATE document_job SET next_attempt_at=clock_timestamp() "
                + "+ INTERVAL '1 day' WHERE id<>? AND state IN ('PENDING','RETRY')", jobId);
        byte[] pdf = "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(pdf));
        CountDownLatch rendering = new CountDownLatch(1);
        CountDownLatch releaseRender = new CountDownLatch(1);
        DocumentPdfRenderer fake = mock(DocumentPdfRenderer.class);
        when(fake.isConfigured()).thenReturn(true);
        when(fake.render(eq(invoiceId), any(DocumentSnapshot.class))).thenAnswer(call -> {
            rendering.countDown();
            assertTrue(releaseRender.await(10, TimeUnit.SECONDS));
            DocumentSnapshot retained = call.getArgument(1);
            return new LocalPdfRenderer.Result(invoiceId, retained.templateVersion(), pdf, checksum);
        });
        DocumentJobWorker worker = new DocumentJobWorker(documentRepository, snapshots,
                fake, localWork);
        UUID token = null;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var render = pool.submit(worker::processOne);
            try {
                assertTrue(rendering.await(10, TimeUnit.SECONDS));
                token = maintenance.prepare("pdf-race-test");
                UUID activeToken = token;
                var quiesce = pool.submit(() -> maintenance.quiesce(activeToken));
                assertFalse(quiesce.isDone());
                releaseRender.countDown();
                assertTrue(render.get(15, TimeUnit.SECONDS));
                assertEquals(MaintenancePhase.QUIESCED,
                        quiesce.get(15, TimeUnit.SECONDS).phase());
                assertArrayEquals(pdf, jdbc.queryForObject(
                        "SELECT pdf_bytes FROM invoice WHERE id=?", byte[].class, invoiceId));
                assertEquals("SUCCEEDED", jdbc.queryForObject(
                        "SELECT state FROM document_job WHERE id=?", String.class, jobId));
                assertFalse(worker.processOne());
            } finally {
                releaseRender.countDown();
                if (token != null) maintenance.release(token, true);
            }
        }
    }

    @Test void ownAllAndManagerOnlyGrantBoundariesAreEnforced() {
        UUID orderId = newOrder();
        UUID otherEmployee = user("EMPLOYEE", "موظف آخر");
        actor(otherEmployee);
        assertThrows(AccessDeniedException.class, () -> invoiceService.issue(orderId,
                "other-" + UUID.randomUUID()));
        UUID manager = user("SYSTEM_MANAGER", "مدير فاحص");
        actor(manager);
        assertThrows(AccessDeniedException.class, () -> invoiceService.issue(orderId,
                "manager-" + UUID.randomUUID()));
        actor(cashier);
        assertEquals(201, invoiceService.issue(orderId,
                "cashier-" + UUID.randomUUID()).statusCode());
    }

    @Test void paidOrRefundedOrderCannotReceiveANewInvoice() {
        UUID orderId = newOrder();
        OrderDocumentInput saved = orderInput(queries.detail(orderId));
        UUID paymentId = UUID.randomUUID();
        UUID receiptId = UUID.randomUUID();
        Instant paidAt = Instant.now().minusSeconds(2);
        transactions.executeWithoutResult(ignored -> {
            CompanySnapshotInput source = companyService.snapshotForIssue();
            LogoSnapshotInput logo = selectedLogo(source);
            long receiptNumber = receiptNumbers.allocateForNewReceipt();
            String display = "R-" + String.format(Locale.ROOT, "%08d", receiptNumber);
            jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                    + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,?,?,?)",
                    paymentId, orderId, cashier, java.sql.Timestamp.from(paidAt),
                    saved.netAmount().value(), saved.vatAmount().value(),
                    saved.grossTotal().value());
            jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?",
                    orderId);
            DocumentSnapshot receipt = receipts.create(new ReceiptSnapshotFactory.Input(
                    source, saved, logo, paymentId, cashier, "أمين أصلي", display, paidAt,
                    null, null, saved.netAmount(), saved.vatAmount(), saved.grossTotal()));
            snapshots.insertReceipt(receiptId, paymentId, orderId, null, receiptNumber,
                    cashier, paidAt, receipt);
        });
        actor(cashier);
        BusinessRuleException paidRejected = assertThrows(BusinessRuleException.class,
                () -> invoiceService.issue(orderId, "paid-" + UUID.randomUUID()));
        assertEquals("INVOICE_ORDER_STATE", paidRejected.code());
        assertEquals("PAID", jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",
                String.class, orderId));
        assertNull(snapshots.loadReceipt(receiptId).payload().get("invoiceIdAtPayment"));
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,"
                    + "refunded_at,net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,?,?,?,?)",
                    UUID.randomUUID(), orderId, paymentId, cashier,
                    java.sql.Timestamp.from(Instant.now()), saved.netAmount().value(),
                    saved.vatAmount().value(), saved.grossTotal().value());
            jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 "
                    + "WHERE id=?", orderId);
        });
        BusinessRuleException rejected = assertThrows(BusinessRuleException.class,
                () -> invoiceService.issue(orderId, "refunded-" + UUID.randomUUID()));
        assertEquals("INVOICE_REFUNDED_ORDER", rejected.code());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM invoice WHERE order_id=?",
                Long.class, orderId));
    }

    private LogoSnapshotInput selectedLogo(CompanySnapshotInput source) {
        if (source.logoAssetId() == null) return null;
        BrandAssetRepository.Asset value = assets.find(source.logoAssetId());
        return new LogoSnapshotInput(value.id(), value.version(), value.checksum(),
                value.imageData());
    }

    private UUID newOrder() {
        actor(creator);
        return orders.create(new OrderCreateRequestDto("عميل مستندات", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null))),
                "order-for-invoice-" + UUID.randomUUID()).resourceId();
    }

    @Test void invoiceAndReceiptRemainReproducibleAfterSettingsCatalogActorLogoAndCacheChanges()
            throws Exception {
        String code = "DOC" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                .toUpperCase(Locale.ROOT);
        var oldLogo = logo(code, 1, Color.BLUE);
        var nextLogo = logo(code, 2, Color.MAGENTA);
        selectCompany("شركة قبل الإصدار", oldLogo.id(), oldLogo.version());

        UUID orderId = orders.create(new OrderCreateRequestDto("عميل <script>alert(1)</script>",
                "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderItemRequestDto(item, 0L,
                        new QuantityAmount(new BigDecimal("1.000")), "ملاحظة <img>", null))),
                "document-" + UUID.randomUUID()).resourceId();
        OrderDocumentInput order = orderInput(queries.detail(orderId));
        UUID invoiceId = UUID.randomUUID();
        AtomicReference<DocumentSnapshot> invoiceCopy = new AtomicReference<>();
        AtomicReference<String> invoiceNumber = new AtomicReference<>();
        transactions.executeWithoutResult(status -> {
            CompanySnapshotInput company = companyService.snapshotForIssue();
            long value = invoiceNumbers.allocateForNewInvoice();
            String number = "I-" + String.format(Locale.ROOT, "%08d", value);
            invoiceNumber.set(number);
            Instant issuedAt = Instant.now();
            DocumentSnapshot snapshot = invoices.create(new InvoiceSnapshotFactory.Input(company,
                    order, oldLogo, cashier, "أمين أصلي", number, issuedAt));
            invoiceCopy.set(snapshot);
            snapshots.insertInvoice(invoiceId, orderId, value, cashier, issuedAt, snapshot);
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                    invoiceId, orderId);
        });
        assertEquals("invoice-v2", invoiceCopy.get().templateVersion());
        assertTrue(invoiceCopy.get().html().contains("data:font/ttf;base64,"));
        assertTrue(invoiceCopy.get().html().contains("data:image/png;base64,"));
        assertTrue(invoiceCopy.get().html().contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assertFalse(invoiceCopy.get().html().contains("<script>"));
        assertFalse(invoiceCopy.get().payload().containsKey("paymentStatus"));
        assertThrows(UnsupportedOperationException.class,
                () -> invoiceCopy.get().payload().put("status", "PAID"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) invoiceCopy.get().payload().get("order"))
                        .put("number", "99999999"));

        selectCompany("شركة بعد الإصدار", nextLogo.id(), nextLogo.version());
        jdbc.update("UPDATE catalog_item SET name_ar='صنف جديد',gross_price=230.00,"
                + "version=version+1 WHERE id=?", item);
        jdbc.update("UPDATE app_user SET display_name='أمين جديد' WHERE id=?", cashier);
        jdbc.update("UPDATE app_user SET display_name='منشئ جديد' WHERE id=?", creator);
        DocumentSnapshot reloadedInvoice = snapshots.loadInvoice(invoiceId);
        assertEquals(invoiceCopy.get().html(), reloadedInvoice.html());
        assertEquals(oldLogo.id(), reloadedInvoice.logoAssetId());
        assertEquals("شركة قبل الإصدار", ((Map<?, ?>) reloadedInvoice.payload()
                .get("company")).get("legalName"));
        assertEquals("صنف قديم", ((Map<?, ?>) ((List<?>) ((Map<?, ?>) reloadedInvoice.payload()
                .get("order")).get("lines")).getFirst()).get("nameAr"));
        assertEquals("أمين أصلي", reloadedInvoice.payload().get("issuerDisplayName"));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE invoice SET snapshot_html='تغيير ممنوع' WHERE id=?", invoiceId));

        UUID paymentId = UUID.randomUUID();
        UUID receiptId = UUID.randomUUID();
        AtomicReference<DocumentSnapshot> receiptCopy = new AtomicReference<>();
        transactions.executeWithoutResult(status -> {
            CompanySnapshotInput company = companyService.snapshotForIssue();
            long value = receiptNumbers.allocateForNewReceipt();
            String number = "R-" + String.format(Locale.ROOT, "%08d", value);
            Instant paidAt = Instant.now();
            jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                    + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,? ,100.00,15.00,115.00)",
                    paymentId, orderId, cashier, java.sql.Timestamp.from(paidAt));
            jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?", orderId);
            DocumentSnapshot snapshot = receipts.create(new ReceiptSnapshotFactory.Input(company,
                    order, nextLogo, paymentId, cashier, "أمين جديد", number, paidAt,
                    invoiceId, invoiceNumber.get(), order.netAmount(), order.vatAmount(),
                    order.grossTotal()));
            receiptCopy.set(snapshot);
            snapshots.insertReceipt(receiptId, paymentId, orderId, invoiceId,
                    value, cashier, paidAt, snapshot);
        });
        assertEquals("tax-invoice-preview-v2", receiptCopy.get().templateVersion());
        selectCompany("شركة بعد السداد", oldLogo.id(), oldLogo.version());
        jdbc.update("UPDATE app_user SET display_name='أمين أحدث' WHERE id=?", cashier);
        jdbc.update("UPDATE invoice SET render_state='FAILED',render_error_code='TEST',"
                + "render_attempts=1 WHERE id=?", invoiceId);
        jdbc.update("UPDATE receipt SET render_state='FAILED',render_error_code='TEST',"
                + "render_attempts=1 WHERE id=?", receiptId);
        assertEquals(invoiceCopy.get().html(), snapshots.loadInvoice(invoiceId).html());
        assertEquals(receiptCopy.get().html(), snapshots.loadReceipt(receiptId).html());
        assertEquals(nextLogo.id(), snapshots.loadReceipt(receiptId).logoAssetId());
        assertEquals("شركة بعد الإصدار", ((Map<?, ?>) snapshots.loadReceipt(receiptId)
                .payload().get("company")).get("legalName"));
        assertEquals(invoiceNumber.get(), snapshots.loadReceipt(receiptId)
                .payload().get("invoiceNumberAtPayment"));
        assertNull(jdbc.queryForObject("SELECT pdf_bytes FROM invoice WHERE id=?", byte[].class, invoiceId));
        assertFreshProcessReproduces(invoiceId, receiptId,
                invoiceCopy.get().html(), receiptCopy.get().html());

        // Simulate an upgraded application retrying two failed render jobs.
        // No current company/logo/catalog/user lookup may alter their saved HTML.
        jdbc.update("UPDATE document_job SET next_attempt_at=clock_timestamp() "
                + "+ INTERVAL '1 day' WHERE state IN ('PENDING','RETRY')");
        UUID invoiceJob = UUID.randomUUID();
        UUID receiptJob = UUID.randomUUID();
        jdbc.update("INSERT INTO document_job(id,invoice_id,state,attempts,next_attempt_at,"
                + "completed_at,last_error_code) VALUES (?,?,'FAILED',5,NULL,clock_timestamp(),'TEST')",
                invoiceJob, invoiceId);
        jdbc.update("INSERT INTO document_job(id,receipt_id,state,attempts,next_attempt_at,"
                + "completed_at,last_error_code) VALUES (?,?,'FAILED',5,NULL,clock_timestamp(),'TEST')",
                receiptJob, receiptId);
        actor(creator);
        assertEquals(DocumentRenderService.RECEIPT_FAILED_MESSAGE,
                renderService.status(DocumentRepository.Kind.RECEIPT, receiptId).message());
        assertEquals("PENDING", renderService.retry(DocumentRepository.Kind.INVOICE,
                invoiceId).jobState());
        assertEquals("PENDING", renderService.retry(DocumentRepository.Kind.RECEIPT,
                receiptId).jobState());
        byte[] regenerated = "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(regenerated));
        DocumentPdfRenderer upgradedRenderer = mock(DocumentPdfRenderer.class);
        when(upgradedRenderer.isConfigured()).thenReturn(true);
        when(upgradedRenderer.render(any(UUID.class), any(DocumentSnapshot.class)))
                .thenAnswer(call -> {
                    UUID id = call.getArgument(0);
                    DocumentSnapshot retained = call.getArgument(1);
                    assertEquals(id.equals(invoiceId) ? invoiceCopy.get().html()
                            : receiptCopy.get().html(), retained.html());
                    return new LocalPdfRenderer.Result(id, retained.templateVersion(),
                            regenerated, checksum);
                });
        DocumentJobWorker upgradedWorker = new DocumentJobWorker(documentRepository,
                snapshots, upgradedRenderer, localWork);
        assertTrue(upgradedWorker.processOne());
        assertTrue(upgradedWorker.processOne());
        assertEquals("SUCCEEDED", jdbc.queryForObject(
                "SELECT state FROM document_job WHERE id=?", String.class, invoiceJob));
        assertEquals("SUCCEEDED", jdbc.queryForObject(
                "SELECT state FROM document_job WHERE id=?", String.class, receiptJob));
        assertArrayEquals(regenerated, documentQueries.invoice(invoiceId).bytes());
        assertArrayEquals(regenerated, documentQueries.receipt(receiptId).bytes());
        assertEquals(invoiceCopy.get().html(), snapshots.loadInvoice(invoiceId).html());
        assertEquals(receiptCopy.get().html(), snapshots.loadReceipt(receiptId).html());
    }

    private void assertFreshProcessReproduces(UUID invoiceId, UUID receiptId,
            String invoiceHtml, String receiptHtml) throws Exception {
        Path disposableRoot = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        Path output = Files.createTempDirectory(disposableRoot, "rowad-snapshot-restart-");
        try {
            // Exclude target/classes and resources: the new JVM can use only the
            // persisted HTML and PostgreSQL JDBC, not the live template or fonts.
            Path testClasses = Path.of(HistoricalSnapshotRendererProbe.class
                    .getProtectionDomain().getCodeSource().getLocation().toURI());
            Path jdbcJar = Path.of(org.postgresql.Driver.class
                    .getProtectionDomain().getCodeSource().getLocation().toURI());
            String classpath = testClasses + java.io.File.pathSeparator + jdbcJar;
            Path java = Path.of(System.getProperty("java.home"), "bin", "java.exe");
            String url = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + SCHEMA;
            Process child = new ProcessBuilder(java.toString(), "-cp", classpath,
                    HistoricalSnapshotRendererProbe.class.getName(), url,
                    invoiceId.toString(), receiptId.toString(), output.toString())
                    .redirectErrorStream(true).start();
            boolean finished = child.waitFor(30, TimeUnit.SECONDS);
            if (!finished) child.destroyForcibly();
            assertTrue(finished, "fresh renderer process timed out");
            String childOutput = new String(child.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
            assertEquals(0, child.exitValue(), "fresh renderer process failed: " + childOutput);
            assertArrayEquals(invoiceHtml.getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(output.resolve("invoice.html")));
            assertArrayEquals(receiptHtml.getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(output.resolve("receipt.html")));
        } finally {
            Files.deleteIfExists(output.resolve("invoice.html"));
            Files.deleteIfExists(output.resolve("receipt.html"));
            Files.delete(output);
        }
    }

    @Test void receiptBeforeInvoiceKeepsAbsentReferenceAndRejectsPartialPayment() {
        OrderDocumentInput order = fixtureOrder();
        CompanySnapshotInput company = new CompanySnapshotInput("شركة اختبار", "123", "456",
                "عنوان", null, null, null, "SAR", "Asia/Riyadh", null, null, 1);
        Instant time = Instant.now();
        var input = new ReceiptSnapshotFactory.Input(company, order, null, UUID.randomUUID(),
                cashier, "أمين الاختبار", "R-00000001", time, null, null,
                order.netAmount(), order.vatAmount(), order.grossTotal());
        DocumentSnapshot snapshot = receipts.create(input);
        assertNull(snapshot.payload().get("invoiceNumberAtPayment"));
        assertFalse(snapshot.html().contains("الفاتورة عند السداد"));
        assertThrows(IllegalArgumentException.class, () -> receipts.create(
                new ReceiptSnapshotFactory.Input(company, order, null, UUID.randomUUID(),
                cashier, "أمين الاختبار", "R-00000002", time, null, null,
                order.netAmount(), order.vatAmount(),
                new com.rowad.shared.api.MoneyAmount(new BigDecimal("114.00")))));
    }

    private OrderDocumentInput fixtureOrder() {
        var amount = new com.rowad.shared.api.MoneyAmount(new BigDecimal("115.00"));
        var zero = new com.rowad.shared.api.MoneyAmount(new BigDecimal("0.00"));
        var net = new com.rowad.shared.api.MoneyAmount(new BigDecimal("100.00"));
        var vat = new com.rowad.shared.api.MoneyAmount(new BigDecimal("15.00"));
        return new OrderDocumentInput(UUID.randomUUID(), "00000000", "منشئ", Instant.now(),
                null, null, null, null, List.of(new OrderDocumentInput.Line(1,
                UUID.randomUUID(), "PRINTING", "طباعة", "PRODUCT", "صنف", "قطعة",
                new QuantityAmount(new BigDecimal("1.000")), null, amount, amount,
                amount, zero, net, vat, amount, 15)), amount, zero, net, vat, amount);
    }

    private OrderDocumentInput orderInput(OrderQueryService.Detail detail) {
        return new OrderDocumentInput(detail.id(), detail.number().display(), detail.creatorName(),
                detail.createdAt().value(), detail.customerName(), detail.customerPhone(),
                detail.buyerVatNumber(), detail.buyerAddress(), detail.lines().stream().map(line ->
                new OrderDocumentInput.Line(line.position(), line.catalogItemId(),
                        line.categoryCode(), line.categoryNameAr(), line.kind(), line.nameAr(),
                        line.unit(), line.quantity(), line.note(), line.catalogUnitGross(),
                        line.appliedUnitGross(), line.grossBeforeDiscount(), line.discountAmount(),
                        line.netAmount(), line.vatAmount(), line.grossAfterDiscount(),
                        line.vatRatePercent())).toList(), detail.totalBeforeDiscount(),
                detail.discountAmount(), detail.netAmount(), detail.vatAmount(), detail.grossTotal());
    }

    private LogoSnapshotInput logo(String code, int version, Color color) throws Exception {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(color); graphics.fillRect(0, 0, 32, 32); }
        finally { graphics.dispose(); }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        byte[] png = bytes.toByteArray();
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png));
        UUID id = UUID.randomUUID();
        assets.insert(id, code, version, "test-logo.png", checksum, png);
        return new LogoSnapshotInput(id, version, checksum, png);
    }

    private void selectCompany(String name, UUID logoId, int logoVersion) {
        jdbc.update("UPDATE company_settings SET legal_name=?,active_logo_asset_id=?,"
                + "active_logo_version=?,version=version+1 WHERE id=1", name, logoId, logoVersion);
    }

    private UUID user(String role, String display) {
        UUID id = UUID.randomUUID();
        String username = "snapshot" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, display);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private long invoiceSequenceValue() throws Exception {
        String url = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + SCHEMA;
        try (Connection migration = DriverManager.getConnection(url,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
             PreparedStatement query = migration.prepareStatement(
                     "SELECT last_value FROM invoice_number_seq");
             ResultSet result = query.executeQuery()) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }
}
