package com.rowad.documents.render;

import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

class SearchablePdfTextTest {
    @Test void removesOnlyRedundantArabicGlyphReplacementsAndPreservesOtherSemantics() throws Exception {
        byte[] original;
        try (var document = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var page = new PDPage(); document.addPage(page);
            var stream = new PDStream(document);
            try (var data = stream.createOutputStream()) {
                data.write(("/Span << /ActualText <FEFF0634> >> BDC EMC\n"
                        + "/Span << /ActualText (Accessible label) >> BDC EMC\n"
                        + "/Span << /ActualText <FEFF063406310643062906200627> >> BDC EMC\n"
                        + "0 0 20 20 re f\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            page.setContents(stream); document.save(out); original = out.toByteArray();
        }
        byte[] corrected = SearchablePdfText.normalize(original);
        try (var document = Loader.loadPDF(corrected)) {
            String content = new String(document.getPage(0).getContents().readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII);
            assertEquals(2, content.split("/ActualText", -1).length - 1);
            assertTrue(content.contains("Accessible label"));
            assertTrue(content.contains("20 20 re"));
        }
        assertArrayEquals(corrected, SearchablePdfText.normalize(corrected));
    }

    @Test @EnabledIfSystemProperty(named="rowad.renderer.raw.pdf.root", matches=".+")
    void normalizesRealChromiumFixturesForNativeSearchAndPixelComparison() throws Exception {
        Path root = Path.of(System.getProperty("rowad.renderer.raw.pdf.root"));
        Path output = root.resolveSibling("pdf-repaired"); Files.createDirectories(output);
        try (var files = Files.list(root)) {
            for (var path : files.filter(p -> p.toString().endsWith(".pdf") && !p.getFileName().toString().startsWith("search-")).toList()) {
                Files.write(output.resolve(path.getFileName()), SearchablePdfText.normalize(Files.readAllBytes(path)));
            }
        }
    }

    @Test @EnabledIfSystemProperty(named="rowad.renderer.jar", matches=".+")
    void retainsARealArabicSearchFixtureBeforeAndAfterMetadataRepair() throws Exception {
        Path root = Path.of(System.getProperty("rowad.renderer.qa.pdf")).getParent();
        Files.createDirectories(root);
        byte[] font;
        try (var input = getClass().getResourceAsStream("/documents/templates/v1/Almarai-Regular.ttf")) {
            assertNotNull(input); font = input.readAllBytes();
        }
        String html = "<!doctype html><html lang=\"ar\" dir=\"rtl\"><head>"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'\">"
                + "<style>@font-face{font-family:Almarai;src:url(data:font/ttf;base64,"
                + java.util.Base64.getEncoder().encodeToString(font)
                + ")}body{font-family:Almarai;font-size:18px}</style></head><body>"
                + "<p>مؤسسة الإبداع شركة الطباعة لوحات إعلانية معارض</p>"
                + "<p>فاتورة العميل المبلغ الإجمالي ضريبة مستحق مدفوع</p>"
                + "<p dir=\"ltr\">ROWAD-SEARCH-2026 0512345678 Q-00000042</p></body></html>";
        byte[] raw = new LocalPdfRenderer.OneShotPdfProcess().render(
                Path.of(System.getProperty("rowad.renderer.jar")), html, java.time.Duration.ofSeconds(30));
        Files.write(root.resolve("search-raw.pdf"), raw);
        Files.write(root.resolve("search-normalized.pdf"), SearchablePdfText.normalize(raw));
    }
}
