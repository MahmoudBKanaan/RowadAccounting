package com.rowad.catalog;

import com.rowad.operations.BusinessRuleException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/** Host-protected approval list; client-supplied flags never approve artwork. */
@Component
public class ApprovedLogoPolicy {
    private final String manifest;

    public ApprovedLogoPolicy(@Value("${rowad.brand.approval-manifest:}") String manifest) {
        this.manifest = manifest;
    }

    public void requireApproved(String variant, String sha256) {
        if (manifest == null || manifest.isBlank()) {
            throw new AccessDeniedException("لم تُعتمد ملفات الشعار في إعدادات المضيف.");
        }
        try {
            Path path = Path.of(manifest);
            if (!path.isAbsolute() || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(path) > 65_536) {
                throw invalidManifest();
            }
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.size() > 200) throw invalidManifest();
            boolean matched = false;
            for (String line : lines) {
                String text = line.strip();
                if (text.isEmpty() || text.startsWith("#")) continue;
                if (!text.matches("[0-9a-f]{64} (FULL_COLOR|MONOCHROME|MONOGRAM)")) {
                    throw invalidManifest();
                }
                if (text.equals(sha256 + " " + variant)) matched = true;
            }
            if (!matched) throw new AccessDeniedException("لم تُعتمد هذه النسخة من الشعار.");
        } catch (IOException | IllegalArgumentException ex) {
            throw invalidManifest();
        }
    }

    private static BusinessRuleException invalidManifest() {
        return BusinessRuleException.unavailable("LOGO_APPROVAL_UNAVAILABLE",
                "قائمة اعتماد الشعار غير متاحة. لم يُحفظ الملف.");
    }
}
