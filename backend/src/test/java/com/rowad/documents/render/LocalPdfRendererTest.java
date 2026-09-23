package com.rowad.documents.render;

import com.rowad.documents.DocumentSnapshot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalPdfRendererTest {
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);

    @Test void rejectsActiveHtmlAndEveryNonlocalReferenceBeforeStartingBrowser() {
        String safe = html("<h1>فاتورة</h1><img src=\"data:image/png;base64,AA==\">");
        DocumentSnapshot snapshot = snapshot(safe);
        assertDoesNotThrow(() -> TrustedSnapshotHtmlPolicy.validate(UUID.randomUUID(), snapshot));
        assertThrows(IllegalArgumentException.class, () -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<img src=\"https://example.invalid/logo.png\">")));
        assertThrows(IllegalArgumentException.class, () -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<style>@import url(https://example.invalid/a.css)</style>")));
        assertThrows(IllegalArgumentException.class, () -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<div style=\"background:url(file:///etc/passwd)\">x</div>")));
        assertThrows(IllegalArgumentException.class, () -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<script>alert(1)</script>")));
        assertThrows(IllegalArgumentException.class, () -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<img src=\"data:image/svg+xml;base64,AA==\">")));
        assertDoesNotThrow(() -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<p>&lt;script&gt;alert(1)&lt;/script&gt;</p>")));
        assertDoesNotThrow(() -> TrustedSnapshotHtmlPolicy.validateHtml(
                html("<p>نص عميل عادي: @import url(https://example.invalid)</p>")));
        assertThrows(IllegalArgumentException.class, () -> TrustedSnapshotHtmlPolicy.validate(
                UUID.randomUUID(), new DocumentSnapshot(Map.of("documentType", "INVOICE",
                        "number", "I-00000001"), safe, "unknown-template", null, null)));
    }

    @Test void oneWorkerAtATimeWithOneWaitingSlotAndDefensivePdfResult() throws Exception {
        Path fakeJar = Files.createTempFile("rowad-render-test-", ".jar");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        try (LocalPdfRenderer renderer = new LocalPdfRenderer(fakeJar, (jar, html, timeout) -> {
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return PDF;
            } finally { active.decrementAndGet(); }
        }); var calls = Executors.newFixedThreadPool(2)) {
            var first = calls.submit(() -> renderer.render(UUID.randomUUID(), snapshot(html("فاتورة"))));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var second = calls.submit(() -> renderer.render(UUID.randomUUID(), snapshot(html("فاتورة"))));
            Thread.sleep(100);
            IllegalStateException busy = assertThrows(IllegalStateException.class,
                    () -> renderer.render(UUID.randomUUID(), snapshot(html("فاتورة"))));
            assertTrue(busy.getMessage().contains("one-worker limit"));
            release.countDown();
            LocalPdfRenderer.Result a = first.get(10, TimeUnit.SECONDS);
            LocalPdfRenderer.Result b = second.get(10, TimeUnit.SECONDS);
            assertEquals(1, maximum.get());
            assertEquals(64, a.sha256().length());
            assertEquals(a.sha256(), b.sha256());
            byte[] copy = a.pdf();
            copy[0] = 'X';
            assertEquals('%', a.pdf()[0]);
        } finally { Files.deleteIfExists(fakeJar); }
    }

    private static DocumentSnapshot snapshot(String html) {
        return new DocumentSnapshot(Map.of("documentType", "INVOICE", "number", "I-00000001"),
                html, "invoice-v2", null, null);
    }

    private static String html(String body) {
        return "<!doctype html><html lang=\"ar\" dir=\"rtl\"><head>"
                + "<meta http-equiv=\"Content-Security-Policy\" "
                + "content=\"default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'\">"
                + "<style></style>"
                + "</head><body>" + body + "</body></html>";
    }
}
