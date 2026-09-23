package com.rowad.documents.render;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** One-shot local Chromium child. It has no HTTP listener or database access. */
public final class LocalPdfRenderProcess {
    private LocalPdfRenderProcess() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("One output path required");
        byte[] input = System.in.readNBytes(TrustedSnapshotHtmlPolicy.MAX_HTML_BYTES + 1);
        if (input.length > TrustedSnapshotHtmlPolicy.MAX_HTML_BYTES) {
            throw new IllegalArgumentException("Document HTML is too large");
        }
        String html = new String(input, StandardCharsets.UTF_8);
        TrustedSnapshotHtmlPolicy.validateHtml(html);
        debug("validated");
        Path output = Path.of(args[0]).toAbsolutePath().normalize();
        if (!Files.isDirectory(output.getParent()) || Files.exists(output)) {
            throw new IllegalArgumentException("Invalid renderer output path");
        }
        AtomicInteger blockedRequests = new AtomicInteger();
        byte[] pdf;
        try (Playwright playwright = Playwright.create()) {
            debug("driver-started");
            Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                    .setHeadless(true)
                    .setArgs(List.of("--disable-background-networking", "--disable-component-update",
                            "--disable-sync", "--no-first-run")));
            debug("browser-started");
            try {
                BrowserContext context = browser.newContext(new Browser.NewContextOptions()
                        .setJavaScriptEnabled(false));
                try {
                    context.route("**/*", route -> {
                        blockedRequests.incrementAndGet();
                        route.abort();
                    });
                    context.setOffline(true);
                    Page page = context.newPage();
                    debug("page-created");
                    page.setDefaultTimeout(20_000);
                    page.setContent(html, new Page.SetContentOptions().setTimeout(20_000));
                    debug("content-loaded");
                    if (blockedRequests.get() != 0) {
                        throw new IllegalArgumentException("External document load blocked");
                    }
                    pdf = page.pdf(new Page.PdfOptions().setPreferCSSPageSize(true)
                            .setPrintBackground(true));
                    debug("pdf-rendered");
                    if (blockedRequests.get() != 0) {
                        throw new IllegalArgumentException("External document load blocked");
                    }
                } finally { context.close(); }
            } finally { browser.close(); }
        }
        if (pdf.length < 8 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new IllegalStateException("Chromium returned an invalid PDF");
        }
        Files.write(output, pdf, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static void debug(String phase) {
        if (Boolean.getBoolean("rowad.renderer.debug")) System.err.println("renderer:" + phase);
    }
}
