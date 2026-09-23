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
        assertTrue(elapsedMs > 0 && elapsedMs < 30_000,
                "BCrypt cost 12 elapsed milliseconds: " + elapsedMs);
        System.out.println("Disposable BCrypt cost 12 measurement (ms): " + elapsedMs);
    }
}
