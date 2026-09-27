package com.rowad;

import com.rowad.identity.UsernameNormalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UsernameNormalizerTests {
    @Test
    void normalizesCaseCompatibilityDigitsAndOuterWhitespace() {
        assertEquals("user12", UsernameNormalizer.normalize("\u00a0ＵＳＥＲ١۲\u00a0"));
        assertEquals("admin@test.com", UsernameNormalizer.normalize(" ADMIN@Test.Com "));
    }

    @Test
    void rejectsInternalSpaceBidiOverrideAndTooShortKey() {
        assertThrows(IllegalArgumentException.class, () -> UsernameNormalizer.normalize("a b"));
        assertThrows(IllegalArgumentException.class, () -> UsernameNormalizer.normalize("ab\u202ec"));
        assertThrows(IllegalArgumentException.class, () -> UsernameNormalizer.normalize("ab"));
        assertThrows(IllegalArgumentException.class, () -> UsernameNormalizer.normalize("admin@@test.com"));
        assertThrows(IllegalArgumentException.class, () -> UsernameNormalizer.normalize("admin@test"));
    }
}
