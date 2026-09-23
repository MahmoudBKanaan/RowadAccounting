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
        if (password == null || password.length < 12 || password.length > 128
                || new String(password).codePoints()
                        .allMatch(point -> Character.isWhitespace(point)
                                || Character.isSpaceChar(point))) {
            throw new IllegalArgumentException("كلمة المرور يجب أن تتكون من ١٢ إلى ١٢٨ حرفاً.");
        }
    }
}
