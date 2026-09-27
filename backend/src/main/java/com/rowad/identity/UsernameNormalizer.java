package com.rowad.identity;

import java.text.Normalizer;
import java.util.Locale;

/** Implements the documented I003 login/uniqueness key; never use display text as the lookup key. */
public final class UsernameNormalizer {
    private UsernameNormalizer() {}

    public static String normalize(String submitted) {
        String accepted = trimEdges(submitted);
        StringBuilder digits = new StringBuilder();
        accepted.codePoints().forEach(codePoint -> {
            if (codePoint >= 0x0660 && codePoint <= 0x0669) {
                digits.append((char) ('0' + codePoint - 0x0660));
            } else if (codePoint >= 0x06F0 && codePoint <= 0x06F9) {
                digits.append((char) ('0' + codePoint - 0x06F0));
            } else {
                digits.appendCodePoint(codePoint);
            }
        });
        String result = Normalizer.normalize(digits, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        int count = result.codePointCount(0, result.length());
        if (count < 3 || count > 64) {
            throw new IllegalArgumentException("اسم المستخدم يجب أن يتكون من ٣ إلى ٦٤ حرفاً");
        }
        int[] points = result.codePoints().toArray();
        if (!Character.isLetterOrDigit(points[0]) || !Character.isLetterOrDigit(points[points.length - 1])) {
            throw new IllegalArgumentException("يجب أن يبدأ اسم المستخدم وينتهي بحرف أو رقم");
        }
        for (int point : points) {
            if (!Character.isLetter(point) && !Character.isDigit(point)
                    && point != '.' && point != '_' && point != '-' && point != '@') {
                throw new IllegalArgumentException("اسم المستخدم يحتوي على رموز غير مسموحة");
            }
        }
        int at = result.indexOf('@');
        if (at >= 0 && (at != result.lastIndexOf('@') || at == 0
                || at == result.length() - 1 || result.charAt(at - 1) == '.'
                || result.charAt(at + 1) == '.' || result.contains("..")
                || !result.substring(at + 1).contains("."))) {
            throw new IllegalArgumentException("صيغة البريد الإلكتروني لاسم المستخدم غير صالحة");
        }
        return result;
    }

    static String trimEdges(String submitted) {
        if (submitted == null) {
            throw new IllegalArgumentException("اسم المستخدم مطلوب");
        }
        int start = 0;
        int end = submitted.length();
        while (start < end && isEdgeWhitespace(submitted.codePointAt(start))) {
            start += Character.charCount(submitted.codePointAt(start));
        }
        while (start < end && isEdgeWhitespace(submitted.codePointBefore(end))) {
            end -= Character.charCount(submitted.codePointBefore(end));
        }
        return submitted.substring(start, end);
    }

    private static boolean isEdgeWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }
}
