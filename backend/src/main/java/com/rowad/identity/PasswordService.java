package com.rowad.identity;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/** Local one-way credential storage. Callers own and clear their input arrays. */
@Component
public final class PasswordService {
    public static final int BCRYPT_COST = 12;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(BCRYPT_COST);

    public String hash(char[] password) {
        validate(password);
        return encoder.encode(new String(password));
    }

    public boolean matches(char[] password, String storedHash) {
        if (password == null || storedHash == null || !storedHash.startsWith("$2")) return false;
        return encoder.matches(new String(password), storedHash);
    }

    public void validate(char[] password) {
        if (password == null) throw invalid();
        String value = new String(password);
        int length = value.codePointCount(0, value.length());
        if (length < 8 || length > 128
                || value.codePoints().noneMatch(point ->
                        Character.getType(point) == Character.LOWERCASE_LETTER)
                || value.codePoints().noneMatch(point ->
                        Character.getType(point) == Character.UPPERCASE_LETTER)
                || value.codePoints().noneMatch(Character::isDigit)) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException(
                "كلمة المرور يجب أن تتكون من ٨ إلى ١٢٨ حرفاً وتحتوي حرفاً صغيراً وحرفاً كبيراً ورقماً.");
    }
}
