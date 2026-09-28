package com.rowad;

import com.rowad.identity.PasswordService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordServiceTests {
    private final PasswordService passwords = new PasswordService();

    @Test
    void hashesWithExplicitCostAndRejectsWeakInput() {
        long start = System.nanoTime();
        String hash = passwords.hash("LocalSetupSecret-2026!".toCharArray());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(hash.startsWith("$2a$12$") || hash.startsWith("$2b$12$"), hash);
        assertNotEquals("LocalSetupSecret-2026!", hash);
        assertTrue(passwords.matches("LocalSetupSecret-2026!".toCharArray(), hash));
        assertFalse(passwords.matches("WrongSecret-2026!".toCharArray(), hash));
        assertThrows(IllegalArgumentException.class, () -> passwords.hash("short".toCharArray()));
        assertDoesNotThrow(() -> passwords.validate("Abcdefg1".toCharArray()));
        assertDoesNotThrow(() -> passwords.validate("Abcdef1!".toCharArray()));
        for (String weak : new String[] { "Abcde1!", "abcdefgh1", "ABCDEFGH1",
                "Abcdefgh", "        ", "Abcdef1".repeat(19) }) {
            assertThrows(IllegalArgumentException.class,
                    () -> passwords.validate(weak.toCharArray()), weak);
        }
        assertTrue(elapsedMs > 0 && elapsedMs < 30_000,
                "BCrypt cost 12 elapsed milliseconds: " + elapsedMs);
        System.out.println("Disposable BCrypt cost 12 measurement (ms): " + elapsedMs);
    }
}
