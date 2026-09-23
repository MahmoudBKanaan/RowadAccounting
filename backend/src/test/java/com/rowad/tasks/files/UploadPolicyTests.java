package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UploadPolicyTests {
    private final UploadPolicy policy = new UploadPolicy("");

    @Test void exactFileLimitAndSeparateMultipartOverhead() {
        assertDoesNotThrow(() -> policy.requireFileSize(100_000_000L));
        assertEquals("FILE_TOO_LARGE", assertThrows(BusinessRuleException.class,
                () -> policy.requireFileSize(100_000_001L)).code());
        assertDoesNotThrow(() -> policy.requireRequestSize(100_000_800L));
        assertEquals("UPLOAD_REQUEST_TOO_LARGE", assertThrows(BusinessRuleException.class,
                () -> policy.requireRequestSize(101_000_001L)).code());
        assertEquals(100_000_000L, UploadPolicy.MAX_FILE_BYTES);
        assertEquals(101_000_000L, UploadPolicy.MAX_MULTIPART_REQUEST_BYTES);
    }

    @Test void boundedStreamCopiesExactLimitAndRejectsTheNextByte() throws Exception {
        assertEquals(100_000_000L, policy.copyBounded(
                new RepeatingInputStream(100_000_000L), OutputStream.nullOutputStream()));
        assertEquals("FILE_TOO_LARGE", assertThrows(BusinessRuleException.class,
                () -> policy.copyBounded(new RepeatingInputStream(100_000_001L),
                        OutputStream.nullOutputStream())).code());
    }

    private static final class RepeatingInputStream extends InputStream {
        private long remaining;
        private RepeatingInputStream(long count) { remaining = count; }
        @Override public int read() {
            if (remaining-- <= 0) return -1;
            return 'x';
        }
        @Override public int read(byte[] bytes, int offset, int length) {
            if (remaining <= 0) return -1;
            int count = (int) Math.min(remaining, length);
            java.util.Arrays.fill(bytes, offset, offset + count, (byte) 'x');
            remaining -= count;
            return count;
        }
    }

    @Test void singleFileTenAttachmentsAndTwoGlobalLeases() {
        policy.requireSingleFile(1);
        assertEquals("UPLOAD_ONE_FILE", assertThrows(BusinessRuleException.class,
                () -> policy.requireSingleFile(2)).code());
        policy.requireAttachmentCapacity(9, 1);
        assertEquals("TASK_ATTACHMENT_LIMIT", assertThrows(BusinessRuleException.class,
                () -> policy.requireAttachmentCapacity(10, 1)).code());
        try (var first = policy.beginStream(); var second = policy.beginStream()) {
            assertEquals("UPLOAD_BUSY", assertThrows(BusinessRuleException.class,
                    policy::beginStream).code());
        }
        assertDoesNotThrow(() -> { try (var third = policy.beginStream()) { } });
    }

    @Test void starterFormatsRejectDisguisedExecutionAndZipIsOff() {
        assertEquals(Set.of("pdf", "ai", "ait", "eps", "epsf", "psd", "psb", "tif",
                "tiff", "jpg", "jpeg", "png", "gif", "bmp", "webp", "svg", "heic",
                "heif", "dng", "raw", "cr2", "cr3", "nef", "arw", "indd", "idml",
                "indt", "xd", "aep", "aepx", "aet", "prproj", "prtl", "mogrt",
                "sesx", "fla", "xfl", "obj", "mtl", "fbx", "stl", "mp4", "mov",
                "avi", "mxf", "wav", "aif", "aiff", "mp3"), policy.allowedExtensions());
        assertEquals("pdf", policy.requireSupported("art.PDF",
                "%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("psd", policy.requireSupported("design.psd",
                "8BPS".getBytes(StandardCharsets.US_ASCII)));
        for (String filename : new String[] {"setup.exe", "script.jsx", "macro.ps1",
                "linked.zip", "../design.pdf", "C:\\design.pdf"}) {
            assertThrows(BusinessRuleException.class, () -> policy.requireSupported(filename,
                    "%PDF-1.7".getBytes(StandardCharsets.US_ASCII)), filename);
        }
        assertEquals("UNSUPPORTED_DESIGN_FILE", assertThrows(BusinessRuleException.class,
                () -> policy.requireSupported("renamed.pdf",
                        new byte[] {'M','Z',0,0})).code());
        assertEquals("UNSUPPORTED_DESIGN_FILE", assertThrows(BusinessRuleException.class,
                () -> policy.requireSupported("active.svg",
                        "<svg onload='alert(1)'>".getBytes(StandardCharsets.US_ASCII))).code());
        assertFalse(policy.linkedAssetZipEnabled());
    }

    @Test void localArchiveChoiceCannotEnableExecutableExtension() throws Exception {
        Path file = Files.createTempFile("rowad-upload-policy-", ".properties");
        try {
            Files.writeString(file, "linked-asset-zip-enabled=true\n");
            UploadPolicy zip = new UploadPolicy(file.toString());
            assertTrue(zip.linkedAssetZipEnabled());
            assertEquals("zip", zip.requireSupported("assets.zip", new byte[] {'P','K',3,4}));
            assertThrows(BusinessRuleException.class,
                    () -> zip.requireSupported("run.exe", new byte[] {'P','K',3,4}));
            Files.writeString(file, "allowed-extensions=pdf,exe\n");
            assertThrows(IllegalStateException.class, () -> new UploadPolicy(file.toString()));
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
