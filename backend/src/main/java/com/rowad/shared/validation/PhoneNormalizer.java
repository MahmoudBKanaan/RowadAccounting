package com.rowad.shared.validation;

/** Canonicalize supported Arabic/Persian mobile digits to ASCII. */
public final class PhoneNormalizer {
    private PhoneNormalizer() {}

    public static String normalize(String raw) {
        if (raw == null) return null;
        StringBuilder result = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char digit = raw.charAt(i);
            if (digit >= '\u0660' && digit <= '\u0669') result.append((char) ('0' + digit - '\u0660'));
            else if (digit >= '\u06f0' && digit <= '\u06f9') result.append((char) ('0' + digit - '\u06f0'));
            else result.append(digit);
        }
        return result.toString();
    }

    public static boolean isValid(String raw) {
        return raw == null || normalize(raw).matches("^05[0-9]{8}$");
    }
}
