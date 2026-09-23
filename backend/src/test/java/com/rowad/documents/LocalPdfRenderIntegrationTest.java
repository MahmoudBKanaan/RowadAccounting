package com.rowad.documents;

import com.rowad.documents.render.LocalPdfRenderer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in native Chromium test; the ordinary clean test phase has no browser artifact yet. */
class LocalPdfRenderIntegrationTest {
    @Test
    @EnabledIfSystemProperty(named = "rowad.renderer.jar", matches = ".+")
    void rendersRetainedArabicInvoiceAndReceiptOfflineWithoutExternalFetches() throws Exception {
        Path jar = Path.of(System.getProperty("rowad.renderer.jar"));
        assertTrue(Files.isRegularFile(jar), "renderer JAR must be packaged first");
        try (LocalPdfRenderer renderer = new LocalPdfRenderer(jar.toString())) {
            for (int count : new int[] {1, 100}) {
                DocumentSnapshot snapshot = InvoiceTemplateV2Test.sampleSnapshot(count);
                UUID documentId = UUID.randomUUID();
                LocalPdfRenderer.Result result = renderer.render(documentId, snapshot);
                assertEquals(documentId, result.documentId());
                assertEquals("invoice-v2", result.templateVersion());
                assertTrue(result.pdf().length > 10_000);
                assertEquals(64, result.sha256().length());
                String evidencePath = System.getProperty("rowad.renderer.qa.pdf");
                if (evidencePath != null && !evidencePath.isBlank()) {
                    Path output = Path.of(evidencePath);
                    if (count > 1) output = output.resolveSibling("invoice-100-lines-test-only.pdf");
                    Files.createDirectories(output.getParent());
                    Files.write(output, result.pdf());
                }
                String external = snapshot.html().replace("</body></html>",
                        "<img src=\"https://example.invalid/tracker.png\"></body></html>");
                DocumentSnapshot altered = new DocumentSnapshot(snapshot.payload(), external,
                        snapshot.templateVersion(), snapshot.logoAssetId(), snapshot.logoVersion());
                assertThrows(IllegalArgumentException.class,
                        () -> renderer.render(documentId, altered));
            }
            DocumentSnapshot receipt = InvoiceIT.sampleReceipt();
            UUID receiptId = UUID.randomUUID();
            LocalPdfRenderer.Result renderedReceipt = renderer.render(receiptId, receipt);
            assertEquals(receiptId, renderedReceipt.documentId());
            assertEquals("receipt-v2", renderedReceipt.templateVersion());
            assertTrue(renderedReceipt.pdf().length > 10_000);
            assertEquals(64, renderedReceipt.sha256().length());
            String evidencePath = System.getProperty("rowad.renderer.qa.pdf");
            if (evidencePath != null && !evidencePath.isBlank()) {
                Path output = Path.of(evidencePath).resolveSibling("receipt-test-only.pdf");
                Files.createDirectories(output.getParent());
                Files.write(output, renderedReceipt.pdf());
            }
        }
    }
}
