package com.rowad.shared.validation;

/** Reject controls and bidi overrides/isolates without changing accepted Arabic text. */
public final class SafeText {
    private SafeText() {}

    public static boolean isSafe(String value) {
        if (value == null) return true;
        for (int i = 0; i < value.length();) {
            int codePoint = value.codePointAt(i);
            if (Character.isSurrogate(value.charAt(i)) && codePoint <= 0xffff) return false;
            int type = Character.getType(codePoint);
            if ((type == Character.CONTROL && codePoint != '\n' && codePoint != '\t')
                    || codePoint == 0x7f || (codePoint >= 0x202a && codePoint <= 0x202e)
                    || (codePoint >= 0x2066 && codePoint <= 0x2069)) return false;
            i += Character.charCount(codePoint);
        }
        return true;
    }
}
