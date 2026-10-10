package com.rowad.documents.render;

import com.rowad.documents.DocumentSnapshot;
import com.rowad.documents.DocumentPdfRenderer;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.CancellationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The app's one bounded local PDF worker; no renderer route or commercial writes. */
@Component
public final class LocalPdfRenderer implements DocumentPdfRenderer, AutoCloseable {
    public static final int MAX_PDF_BYTES = 20_000_000;
    private static final Duration RENDER_TIMEOUT = Duration.ofSeconds(90);

    public record Result(UUID documentId, String templateVersion, byte[] pdf, String sha256) {
        public Result {
            pdf = Arrays.copyOf(pdf, pdf.length);
        }
        @Override public byte[] pdf() { return Arrays.copyOf(pdf, pdf.length); }
    }

    @FunctionalInterface
    interface PdfProcess {
        byte[] render(Path helperJar, String trustedHtml, Duration timeout) throws Exception;
    }

    private final Path helperJar;
    private final PdfProcess process;
    private final ThreadPoolExecutor worker;

    @Autowired
    public LocalPdfRenderer(@Value("${ROWAD_RENDERER_JAR:}") String configuredJar) {
        this(configuredJar == null || configuredJar.isBlank() ? null : Path.of(configuredJar),
                new OneShotPdfProcess());
    }

    LocalPdfRenderer(Path helperJar, PdfProcess process) {
        this.helperJar = helperJar;
        this.process = process;
        this.worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1), task -> {
                    Thread thread = new Thread(task, "rowad-local-pdf-worker");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.worker.prestartCoreThread();
    }

    @Override public boolean isConfigured() {
        return helperJar != null && Files.isRegularFile(helperJar);
    }

    @Override
    public Result render(UUID documentId, DocumentSnapshot snapshot) {
        TrustedSnapshotHtmlPolicy.validate(documentId, snapshot);
        byte[] pdf = renderTrustedHtml(snapshot.html());
        return new Result(documentId, snapshot.templateVersion(), pdf, sha256(pdf));
    }

    /** Report layouts share the exact same single Chromium queue as documents. */
    public byte[] renderReportHtml(String html) {
        TrustedSnapshotHtmlPolicy.validateHtml(html);
        return renderTrustedHtml(html);
    }

    private byte[] renderTrustedHtml(String html) {
        if (!isConfigured()) {
            throw new IllegalStateException("Local PDF renderer artifact is not configured");
        }
        Future<byte[]> task;
        try {
            task = worker.submit(() -> validatedPdf(process.render(helperJar, html, RENDER_TIMEOUT)));
        } catch (RejectedExecutionException busy) {
            throw new IllegalStateException("Local PDF renderer is at its one-worker limit", busy);
        }
        try {
            return task.get(RENDER_TIMEOUT.multipliedBy(2).plusSeconds(5).toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            worker.remove((Runnable) task);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("PDF rendering interrupted", interrupted);
        } catch (TimeoutException timeout) {
            task.cancel(true);
            worker.remove((Runnable) task);
            throw new IllegalStateException("PDF rendering exceeded its time limit", timeout);
        } catch (CancellationException cancelled) {
            throw new IllegalStateException("PDF rendering cancelled during shutdown", cancelled);
        } catch (ExecutionException failure) {
            throw new IllegalStateException("Local PDF rendering failed", failure.getCause());
        }
    }

    private static byte[] validatedPdf(byte[] pdf) throws IOException {
        if (pdf.length < 8 || pdf.length > MAX_PDF_BYTES
                || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new IllegalStateException("Local renderer produced invalid PDF bytes");
        }
        pdf = SearchablePdfText.normalize(pdf);
        if (pdf.length > MAX_PDF_BYTES) throw new IllegalStateException("Rendered PDF exceeds the local size limit");
        return pdf;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }

    @PreDestroy
    @Override public void close() {
        for (Runnable queued : worker.shutdownNow()) {
            if (queued instanceof Future<?> future) future.cancel(true);
        }
    }

    static final class OneShotPdfProcess implements PdfProcess {
        @Override public byte[] render(Path helperJar, String trustedHtml, Duration timeout)
                throws Exception {
            Path scratch = Files.createTempDirectory("rowad-pdf-render-");
            Path output = scratch.resolve("rendered.pdf");
            Path input = scratch.resolve("trusted.html");
            Process child = null;
            try {
                // A regular file keeps the worker out of an uninterruptible
                // native stdin write if the child stops consuming HTML.
                Files.writeString(input, trustedHtml, StandardCharsets.UTF_8);
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                Path java = Path.of(System.getProperty("java.home"), "bin",
                        System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
                child = new ProcessBuilder(java.toString(), "-Xms32m", "-Xmx128m",
                        "-XX:TieredStopAtLevel=1",
                        "-Djava.awt.headless=true", "-jar", helperJar.toString(), output.toString())
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectInput(input.toFile())
                        .start();
                if (!child.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    throw new IllegalStateException("Chromium render process timed out");
                }
                if (child.exitValue() != 0 || !Files.isRegularFile(output)) {
                    throw new IllegalStateException("Chromium render process failed");
                }
                long size = Files.size(output);
                if (size <= 0 || size > MAX_PDF_BYTES) {
                    throw new IllegalStateException("Rendered PDF exceeds the local size limit");
                }
                return Files.readAllBytes(output);
            } finally {
                // Cancellation must not interrupt the cleanup itself. Windows can
                // release inherited file handles shortly after process termination.
                boolean interrupted = Thread.interrupted();
                try {
                    if (child != null) {
                        ProcessHandle[] descendants = child.descendants().toArray(ProcessHandle[]::new);
                        for (ProcessHandle descendant : descendants) descendant.destroyForcibly();
                        if (child.isAlive()) child.destroyForcibly();
                        child.waitFor(5, TimeUnit.SECONDS);
                        child.getOutputStream().close();
                        child.getInputStream().close();
                        child.getErrorStream().close();
                    }
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    while (true) {
                        try {
                            Files.deleteIfExists(output);
                            Files.deleteIfExists(input);
                            Files.deleteIfExists(scratch);
                            break;
                        } catch (IOException busy) {
                            if (System.nanoTime() >= deadline) throw busy;
                            Thread.sleep(25);
                        }
                    }
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
        }
    }
}
