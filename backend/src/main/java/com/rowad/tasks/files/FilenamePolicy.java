package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.ContentDisposition;
import org.springframework.stereotype.Component;

/** Keeps a human-readable name only; storage paths always use unrelated UUIDs. */
@Component
public final class FilenamePolicy {
    private static final Set<String> WINDOWS_DEVICES = Set.of("con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    public record SafeName(String displayName, String extension) {
        /** For authenticated downloads; callers must never hand-build this header. */
        public String attachmentDisposition() {
            return ContentDisposition.attachment().filename(displayName, StandardCharsets.UTF_8)
                    .build().toString();
        }
    }

    public SafeName requireSafe(String original) {
        if (original == null) return invalid();
        String name = Normalizer.normalize(original, Normalizer.Form.NFC).trim();
        String lowered = name.toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.length() > 255
                || name.getBytes(StandardCharsets.UTF_8).length > 255
                || name.startsWith(".") || name.endsWith(".") || name.endsWith(" ")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf(':') >= 0 || name.indexOf('<') >= 0
                || name.indexOf('>') >= 0 || name.indexOf('"') >= 0
                || name.indexOf('|') >= 0 || name.indexOf('?') >= 0
                || name.indexOf('*') >= 0 || lowered.contains("%2f")
                || lowered.contains("%5c")) return invalid();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isISOControl(ch) || ch == '\u202a' || ch == '\u202b'
                    || ch == '\u202c' || ch == '\u202d' || ch == '\u202e'
                    || ch == '\u2066' || ch == '\u2067' || ch == '\u2068'
                    || ch == '\u2069') return invalid();
        }
        int dot = name.lastIndexOf('.');
        if (dot < 1 || dot == name.length() - 1) return invalid();
        String base = name.substring(0, dot).toLowerCase(Locale.ROOT);
        if (WINDOWS_DEVICES.contains(base)) return invalid();
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!extension.matches("[a-z0-9]{1,16}")) return invalid();
        return new SafeName(name, extension);
    }

    private static <T> T invalid() {
        throw BusinessRuleException.invalidInput("UPLOAD_FILENAME", "اسم الملف غير صالح.");
    }
}
