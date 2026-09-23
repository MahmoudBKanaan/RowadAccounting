package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FileValidationServiceTests {
    @TempDir Path root;
    private final UploadPolicy uploadPolicy = new UploadPolicy("");
    private final FilenamePolicy filenames = new FilenamePolicy();
    private final FileValidationService files = new FileValidationService(uploadPolicy, filenames);

    @Test void benignPdfUsesSafeNameRandomPathExactBytesAndStreamingSha() throws Exception {
        byte[] pdf = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n"
                .getBytes(StandardCharsets.US_ASCII);
        Path internal = root.resolve(java.util.UUID.randomUUID() + ".part");
        var result = files.validateAndCopy(new ByteArrayInputStream(pdf),
                "تصميم عميل.pdf", internal);
        assertEquals("تصميم عميل.pdf", result.displayName());
        assertEquals("application/pdf", result.classification());
        assertEquals(pdf.length, result.byteSize());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf)),
                result.sha256());
        assertArrayEquals(pdf, Files.readAllBytes(internal));
        assertFalse(internal.getFileName().toString().contains("تصميم"));
        assertTrue(filenames.requireSafe(result.displayName()).attachmentDisposition()
                .startsWith("attachment;"));
    }

    @Test void nativeProjectIsExplicitlyOpaqueAndNeverOpened() throws Exception {
        byte[] nativeFile = "opaque InDesign fixture bytes".getBytes(StandardCharsets.US_ASCII);
        var result = files.validateAndCopy(new ByteArrayInputStream(nativeFile),
                "layout.indd", root.resolve("native.part"));
        assertEquals("application/vnd.adobe.opaque", result.classification());
    }

    @Test void hostileNamesAndRenamedExecutableNeverLeaveAcceptedFile() throws Exception {
        for (String name : new String[] {"../design.pdf", "C:\\design.pdf", "/tmp/design.pdf",
                "design\0.pdf", "CON.pdf", "design\r\n.pdf", "dir\\design.pdf",
                "a".repeat(256) + ".pdf", "bad\u202e.pdf", "design%5cpayload.pdf"}) {
            Path target = root.resolve(java.util.UUID.randomUUID() + ".part");
            assertThrows(BusinessRuleException.class,
                    () -> files.validateAndCopy(new ByteArrayInputStream("%PDF-1.7".getBytes()),
                            name, target), name);
            assertFalse(Files.exists(target), name);
        }
        Path renamed = root.resolve("renamed.part");
        assertEquals("UNSUPPORTED_DESIGN_FILE", assertThrows(BusinessRuleException.class,
                () -> files.validateAndCopy(new ByteArrayInputStream(new byte[] {'M','Z',0,0}),
                        "artwork.pdf", renamed)).code());
        assertFalse(Files.exists(renamed));
    }

    @Test void activePdfSvgAndDisguisedHtmlFailAndDeleteStaging() throws Exception {
        reject("active.pdf", "%PDF-1.7\n/JavaScript (alert 1)\n%%EOF");
        reject("active.svg", "<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>");
        reject("external.svg", "<svg xmlns='http://www.w3.org/2000/svg'>"
                + "<image href='https://example.invalid/a.png'/></svg>");
        reject("entity.svg", "<!DOCTYPE svg [<!ENTITY x SYSTEM 'file:///etc/passwd'>]>"
                + "<svg>&x;</svg>");
        reject("fake.png", "<html><script>alert(1)</script></html>");
        var safe = files.validateAndCopy(new ByteArrayInputStream(
                "<svg xmlns='http://www.w3.org/2000/svg'><rect width='1' height='1'/></svg>"
                        .getBytes(StandardCharsets.UTF_8)),
                "passive.svg", root.resolve("passive.part"));
        assertEquals("image/svg+xml", safe.classification());
    }

    @Test void archiveEntriesAreInspectedWithoutExtraction() throws Exception {
        Path config = Files.createTempFile(root, "policy", ".properties");
        Files.writeString(config, "linked-asset-zip-enabled=true\n");
        FileValidationService zipFiles = new FileValidationService(
                new UploadPolicy(config.toString()), filenames);
        byte[] safe = zip("assets/design.ai", "opaque");
        var result = zipFiles.validateAndCopy(new ByteArrayInputStream(safe),
                "assets.zip", root.resolve("zip.part"));
        assertEquals("application/zip", result.classification());
        assertTrue(Files.isRegularFile(root.resolve("zip.part")));
        assertFalse(Files.exists(root.resolve("assets")));
        Path bad = root.resolve("badzip.part");
        assertThrows(BusinessRuleException.class, () -> zipFiles.validateAndCopy(
                new ByteArrayInputStream(zip("../run.exe", "MZ")), "assets.zip", bad));
        assertFalse(Files.exists(bad));
    }

    private void reject(String name, String content) throws Exception {
        Path target = root.resolve(java.util.UUID.randomUUID() + ".part");
        assertEquals("UNSUPPORTED_DESIGN_FILE", assertThrows(BusinessRuleException.class,
                () -> files.validateAndCopy(new ByteArrayInputStream(
                        content.getBytes(StandardCharsets.UTF_8)), name, target)).code());
        assertFalse(Files.exists(target));
    }

    private static byte[] zip(String name, String content) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream output = new ZipOutputStream(bytes)) {
            output.putNextEntry(new ZipEntry(name));
            output.write(content.getBytes(StandardCharsets.US_ASCII));
            output.closeEntry();
        }
        return bytes.toByteArray();
    }
}
