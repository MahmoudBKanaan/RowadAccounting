package com.rowad.identity;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Manager-only, local, one-use temporary credential; no shared recovery secret. */
@Service
public final class PasswordResetService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PasswordService passwords;
    private final AuthorizationPolicy authorization;
    private final SessionRevocationService revocations;
    private final BusinessMutationInterceptor mutations;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            PasswordService passwords, AuthorizationPolicy authorization,
            SessionRevocationService revocations, BusinessMutationInterceptor mutations) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.passwords = passwords;
        this.authorization = authorization;
        this.revocations = revocations;
        this.mutations = mutations;
    }

    public record ResetCredential(UUID userId, String temporaryPassword, Instant expiresAt) {}

    public ResetCredential reset(UUID targetId) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        authorization.requireProtectedManagerGrant(actor, "users.manage");
        if (actor.id().equals(targetId)) {
            throw BusinessRuleException.conflict("SELF_RESET_BLOCKED",
                    "غيّر كلمة مرورك من إعدادات الحساب بدلاً من إعادة ضبط حسابك الإداري.");
        }
        byte[] secret = new byte[24];
        random.nextBytes(secret);
        String temporaryPassword = "Aa1" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(secret);
        java.util.Arrays.fill(secret, (byte) 0);
        String hash = passwords.hash(temporaryPassword.toCharArray());
        Instant expiry = transactions.execute(status -> {
            mutations.admit();
            List<Boolean> active = jdbc.query("SELECT active FROM app_user WHERE id = ? FOR UPDATE",
                    (row, index) -> row.getBoolean(1), targetId);
            if (active.isEmpty()) throw BusinessRuleException.notFound("USER_NOT_FOUND",
                    "لم يتم العثور على المستخدم.");
            if (!active.getFirst()) throw BusinessRuleException.conflict("USER_DISABLED",
                    "الحساب معطل؛ فعّله وفق إجراء إدارة المستخدمين أولاً.");
            jdbc.update("UPDATE app_user SET password_hash = ?, must_change_password = true, "
                    + "temporary_credential_expires_at = clock_timestamp() + INTERVAL '1 hour', "
                    + "temporary_credential_used_at = NULL, temporary_credential_one_use = true, "
                    + "updated_at = clock_timestamp() "
                    + "WHERE id = ?", hash, targetId);
            revocations.revoke(targetId);
            return jdbc.queryForObject("SELECT temporary_credential_expires_at FROM app_user "
                    + "WHERE id = ?", (row, index) -> row.getTimestamp(1).toInstant(), targetId);
        });
        return new ResetCredential(targetId, temporaryPassword, expiry);
    }
}
