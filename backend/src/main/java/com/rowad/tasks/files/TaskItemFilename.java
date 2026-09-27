package com.rowad.tasks.files;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;

/** A task attachment's public name comes from its immutable saved order line. */
public final class TaskItemFilename {
    private TaskItemFilename() {}

    public static String forItem(String itemName, BigDecimal widthCm,
            BigDecimal lengthCm, String originalName) {
        FilenamePolicy policy = new FilenamePolicy();
        String extension = policy.requireSafe(originalName).extension();
        String suffix = (widthCm == null ? "" : "-" + number(widthCm))
                + (lengthCm == null ? "" : "-" + number(lengthCm)) + "." + extension;
        String base = clean(itemName);
        int budget = 255 - suffix.getBytes(StandardCharsets.UTF_8).length;
        String result = fit(base, budget) + suffix;
        try {
            return policy.requireSafe(result).displayName();
        } catch (com.rowad.operations.BusinessRuleException unsafe) {
            // Leading dots and device names are valid catalogue text, but not safe stems.
            return policy.requireSafe("item-" + fit(base, budget - 5) + suffix)
                    .displayName();
        }
    }

    private static String fit(String base, int budget) {
        StringBuilder trimmed = new StringBuilder();
        int bytes = 0;
        for (int offset = 0; offset < base.length();) {
            int point = base.codePointAt(offset);
            String next = new String(Character.toChars(point));
            int nextBytes = next.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + nextBytes > budget) break;
            trimmed.append(next);
            bytes += nextBytes;
            offset += Character.charCount(point);
        }
        String stem = trimmed.toString().strip().replaceAll("[. ]+$", "");
        return stem.isBlank() ? "item" : stem;
    }

    private static String number(BigDecimal value) {
        if (value.signum() <= 0) throw new IllegalArgumentException("Dimension must be positive");
        return value.stripTrailingZeros().toPlainString();
    }

    private static String clean(String raw) {
        String name = raw == null ? "" : Normalizer.normalize(raw, Normalizer.Form.NFC);
        StringBuilder safe = new StringBuilder();
        for (int offset = 0; offset < name.length();) {
            int point = name.codePointAt(offset);
            offset += Character.charCount(point);
            if (Character.isISOControl(point) || point >= 0x202a && point <= 0x202e
                    || point >= 0x2066 && point <= 0x2069
                    || "/\\:<>\"|?*%".indexOf(point) >= 0) safe.append('-');
            else safe.appendCodePoint(point);
        }
        String result = safe.toString().strip().replaceAll("[. ]+$", "");
        return result.isBlank() ? "item" : result;
    }
}
