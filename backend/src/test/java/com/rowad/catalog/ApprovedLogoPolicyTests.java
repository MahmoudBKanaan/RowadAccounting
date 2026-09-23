package com.rowad.catalog;

import com.rowad.operations.BusinessRuleException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApprovedLogoPolicyTests {
    @TempDir Path temporary;

    @Test
    void exactHostApprovedDigestAndVariantAreRequired() throws Exception {
        String checksum = "a".repeat(64);
        Path manifest = temporary.resolve("approved.txt");
        Files.writeString(manifest, "# approved fixture only\n" + checksum + " FULL_COLOR\n");
        ApprovedLogoPolicy policy = new ApprovedLogoPolicy(manifest.toAbsolutePath().toString());
        assertDoesNotThrow(() -> policy.requireApproved("FULL_COLOR", checksum));
        assertThrows(AccessDeniedException.class,
                () -> policy.requireApproved("MONOGRAM", checksum));
        assertThrows(AccessDeniedException.class,
                () -> policy.requireApproved("FULL_COLOR", "b".repeat(64)));
        Files.writeString(manifest, checksum + " FULL_COLOR\ninvalid rule\n");
        assertThrows(BusinessRuleException.class,
                () -> policy.requireApproved("FULL_COLOR", checksum));
        Files.delete(manifest);
        assertThrows(BusinessRuleException.class,
                () -> policy.requireApproved("FULL_COLOR", checksum));
    }
}
