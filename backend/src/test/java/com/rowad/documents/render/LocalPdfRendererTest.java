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
import org.junit.jupiter.api.io.TempDir;
import java.time.Duration;
import java.util.jar.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

import static org.junit.jupiter.api.Assertions.*;

class LocalPdfRendererTest {
    @TempDir Path fixture;
    private static final byte[] PDF = validPdf();

    private static byte[] validPdf() {
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument();
                var out = new java.io.ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(out); return out.toByteArray();
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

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

    @Test void shutdownCompletesBothActiveAndQueuedCallersPromptly() throws Exception {
        Path jar = Files.createFile(fixture.resolve("configured.jar"));
        var entered = new CountDownLatch(1);
        try (var renderer = new LocalPdfRenderer(jar, (j, h, t) -> {
            entered.countDown(); new CountDownLatch(1).await(); return PDF;
        }); var callers = Executors.newFixedThreadPool(2)) {
            var first = callers.submit(() -> renderer.renderReportHtml(html("فاتورة")));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var second = callers.submit(() -> renderer.renderReportHtml(html("فاتورة")));
            var field = LocalPdfRenderer.class.getDeclaredField("worker"); field.setAccessible(true);
            var worker = (ThreadPoolExecutor) field.get(renderer);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (worker.getQueue().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(1, worker.getQueue().size());
            renderer.close();
            assertThrows(ExecutionException.class, () -> first.get(3, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> second.get(3, TimeUnit.SECONDS));
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS));
        }
    }

    @Test void timeoutCoversAChildThatNeverReadsItsLargeInputAndCleansScratch() throws Exception {
        Path jar = unreadChildJar();
        long begin = System.nanoTime();
        assertThrows(IllegalStateException.class, () -> new LocalPdfRenderer.OneShotPdfProcess()
                .render(jar, html("a".repeat(2_000_000)), Duration.ofMillis(800)));
        assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(5));
        assertChildAndScratchGone();
    }

    @Test void callerCancellationKillsANonReadingChildAndReleasesTheWorker() throws Exception {
        Path jar = unreadChildJar();
        try (var renderer = new LocalPdfRenderer(jar.toString()); var callers = Executors.newSingleThreadExecutor()) {
            var call = callers.submit(() -> renderer.renderReportHtml(html("a".repeat(2_000_000))));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Files.exists(fixture.resolve("child.pid")) && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue(Files.exists(fixture.resolve("child.pid")));
            call.cancel(true);
            assertChildAndScratchGone();
            var field = LocalPdfRenderer.class.getDeclaredField("worker"); field.setAccessible(true);
            var worker = (ThreadPoolExecutor) field.get(renderer);
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (worker.getActiveCount() != 0 && System.nanoTime() < deadline) Thread.sleep(20);
            assertEquals(0, worker.getActiveCount());
        }
    }

    private Path unreadChildJar() throws Exception {
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, UnreadInputChild.class.getName());
        Path jar = fixture.resolve("unread.jar");
        String entry = UnreadInputChild.class.getName().replace('.', '/') + ".class";
        try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest);
                var bytes = UnreadInputChild.class.getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(bytes); out.putNextEntry(new JarEntry(entry)); bytes.transferTo(out); out.closeEntry();
        }
        return jar;
    }

    private void assertChildAndScratchGone() throws Exception {
        Path marker = fixture.resolve("child.pid");
        if (!Files.exists(marker)) return; // timeout may precede JVM startup
        long pid = Long.parseLong(Files.readString(marker));
        Path scratch = Path.of(Files.readString(fixture.resolve("scratch.path")));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) || Files.exists(scratch))
                && System.nanoTime() < deadline) Thread.sleep(20);
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        assertFalse(Files.exists(scratch));
    }

    public static class UnreadInputChild {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(UnreadInputChild.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
            Files.writeString(root.resolve("scratch.path"), Path.of(args[0]).getParent().toString());
            Files.writeString(root.resolve("child.pid"), Long.toString(ProcessHandle.current().pid()));
            Thread.sleep(60_000);
        }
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
