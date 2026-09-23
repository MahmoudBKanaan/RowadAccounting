package com.rowad.identity;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.rowad.operations.BusinessMutationInterceptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Resolves only the local database identity; never accepts a client actor ID. */
@Service
public final class AuthenticationService {
    public static final String BAD_CREDENTIALS = "اسم المستخدم أو كلمة المرور غير صحيحة.";
    private final JdbcTemplate jdbc;
    private final PasswordService passwords;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final BusinessMutationInterceptor mutations;
    private final String dummyHash;

    public AuthenticationService(JdbcTemplate jdbc, PasswordService passwords, Clock clock,
            PlatformTransactionManager manager, BusinessMutationInterceptor mutations) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
        this.mutations = mutations;
        this.dummyHash = passwords.hash(UUID.randomUUID().toString().toCharArray());
    }

    public record Identity(UUID id, String username, String displayName,
            boolean mustChangePassword, long authVersion) {}

    public Identity authenticate(String username, char[] candidate) {
        return transactions.execute(status -> authenticateLocked(username, candidate));
    }

    private Identity authenticateLocked(String username, char[] candidate) {
        String normalized;
        try { normalized = UsernameNormalizer.normalize(username); }
        catch (IllegalArgumentException invalid) { normalized = null; }
        List<Row> rows = load(normalized, false);
        Row found = rows.isEmpty() ? null : rows.getFirst();
        // Ordinary authentication only reads identity/session data. A one-use
        // credential consumes business identity state, so admit that write
        // before taking the user row lock and re-read under the lock.
        if (found != null && found.mustChange() && found.oneUse()) {
            // Invalid credentials must not disclose whether this account is
            // one-use merely because maintenance is active.
            if (!passwords.matches(candidate, found.hash()) || !found.active()
                    || found.temporaryUsed() != null
                    || (found.temporaryExpiry() != null
                            && !clock.instant().isBefore(found.temporaryExpiry()))) {
                throw new BadCredentialsException(BAD_CREDENTIALS);
            }
            mutations.admit();
            rows = load(normalized, true);
            found = rows.isEmpty() ? null : rows.getFirst();
        }
        boolean matches = passwords.matches(candidate, found == null ? dummyHash : found.hash());
        if (found == null || !matches || !found.active()
                || (found.mustChange()
                        && ((found.temporaryExpiry() != null
                                && !clock.instant().isBefore(found.temporaryExpiry()))
                                || (found.oneUse() && found.temporaryUsed() != null)))) {
            throw new BadCredentialsException(BAD_CREDENTIALS);
        }
        if (found.mustChange() && found.oneUse()) {
            jdbc.update("UPDATE app_user SET temporary_credential_used_at = clock_timestamp() "
                    + "WHERE id = ?", found.id());
        }
        return new Identity(found.id(), found.username(), found.displayName(),
                found.mustChange(), found.version());
    }

    private record Row(UUID id, String username, String displayName, String hash,
            boolean active, boolean mustChange, Instant temporaryExpiry,
            Instant temporaryUsed, boolean oneUse, long version) {}

    private List<Row> load(String normalized, boolean lock) {
        return normalized == null ? List.of() : jdbc.query(
                "SELECT id, username, display_name, password_hash, active, must_change_password, "
                + "temporary_credential_expires_at, temporary_credential_used_at, "
                + "temporary_credential_one_use, auth_version FROM app_user "
                + "WHERE normalized_username = ?" + (lock ? " FOR UPDATE" : ""),
                (row, index) -> new Row(row.getObject(1, UUID.class), row.getString(2),
                        row.getString(3), row.getString(4), row.getBoolean(5),
                        row.getBoolean(6), row.getTimestamp(7) == null
                                ? null : row.getTimestamp(7).toInstant(),
                        row.getTimestamp(8) == null ? null : row.getTimestamp(8).toInstant(),
                        row.getBoolean(9), row.getLong(10)), normalized);
    }

    public Identity current(SessionActor actor) {
        List<Identity> rows = jdbc.query("SELECT id, username, display_name, must_change_password, "
                + "auth_version FROM app_user WHERE id = ? AND active = true",
                (row, index) -> new Identity(row.getObject(1, UUID.class), row.getString(2),
                        row.getString(3), row.getBoolean(4), row.getLong(5)), actor.userId());
        if (rows.size() != 1 || rows.getFirst().authVersion() != actor.authVersion()) {
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "Rowad session revoked");
        }
        return rows.getFirst();
    }
}
