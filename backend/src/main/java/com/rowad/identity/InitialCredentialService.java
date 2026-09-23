package com.rowad.identity;

import com.rowad.operations.BusinessMutationInterceptor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Completes first-use password change; an expired setup credential cannot be used. */
@Service
public final class InitialCredentialService {
    private static final String GENERIC_FAILURE = "اسم المستخدم أو كلمة المرور غير صحيحة، أو انتهت صلاحية بيانات الدخول.";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PasswordService passwords;
    private final SessionRevocationService revocations;
    private final BusinessMutationInterceptor mutations;

    public InitialCredentialService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            PasswordService passwords, SessionRevocationService revocations,
            BusinessMutationInterceptor mutations) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.passwords = passwords;
        this.revocations = revocations;
        this.mutations = mutations;
    }

    public void changeInitialCredential(UUID authenticatedUserId, char[] current, char[] replacement) {
        change(authenticatedUserId, current, replacement, true);
    }

    public void changeCredential(UUID authenticatedUserId, char[] current, char[] replacement) {
        change(authenticatedUserId, current, replacement, false);
    }

    private void change(UUID authenticatedUserId, char[] current, char[] replacement,
            boolean requireInitial) {
        passwords.validate(replacement);
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            record Credential(String hash, boolean active, boolean mustChange, Instant expiry) {}
            List<Credential> rows = jdbc.query("SELECT password_hash, active, must_change_password, "
                    + "temporary_credential_expires_at FROM app_user WHERE id = ? FOR UPDATE",
                    (row, index) -> new Credential(row.getString(1), row.getBoolean(2),
                            row.getBoolean(3), row.getTimestamp(4) == null
                                    ? null : row.getTimestamp(4).toInstant()), authenticatedUserId);
            if (rows.size() != 1) throw new IllegalArgumentException(GENERIC_FAILURE);
            Credential credential = rows.getFirst();
            Instant databaseNow = jdbc.queryForObject("SELECT clock_timestamp()",
                    (row, index) -> row.getTimestamp(1).toInstant());
            if (!credential.active() || (requireInitial && !credential.mustChange())
                    || (credential.mustChange() && credential.expiry() != null
                        && (databaseNow == null || !databaseNow.isBefore(credential.expiry())))
                    || !passwords.matches(current, credential.hash())
                    || passwords.matches(replacement, credential.hash())) {
                throw new IllegalArgumentException(GENERIC_FAILURE);
            }
            jdbc.update("UPDATE app_user SET password_hash = ?, must_change_password = false, "
                    + "temporary_credential_expires_at = NULL, temporary_credential_used_at = NULL, "
                    + "temporary_credential_one_use = false, "
                    + "updated_at = clock_timestamp() WHERE id = ?",
                    passwords.hash(replacement), authenticatedUserId);
            revocations.revoke(authenticatedUserId);
        });
    }
}
