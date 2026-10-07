package com.rowad.identity;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit, single-use local setup operation; never invoked by application startup. */
public final class BootstrapManagerInitializer {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PasswordService passwords;

    public BootstrapManagerInitializer(JdbcTemplate jdbc, PlatformTransactionManager manager,
            PasswordService passwords) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.passwords = passwords;
    }

    public UUID bootstrap(String username, String displayName, char[] initialCredential) {
        String normalized = UsernameNormalizer.normalize(username);
        if (displayName == null || displayName.isBlank() || displayName.length() > 200) {
            throw new IllegalArgumentException("اسم العرض مطلوب ولا يتجاوز ٢٠٠ حرف.");
        }
        passwords.validate(initialCredential);
        return transactions.execute(status -> {
            // Share lock with the maintenance write barrier for the full transaction.
            String maintenance = jdbc.queryForObject("SELECT phase FROM maintenance_state "
                    + "WHERE singleton_id = 1 FOR SHARE", String.class);
            if (!"IDLE".equals(maintenance)) throw new IllegalStateException("الصيانة نشطة؛ تعذر التهيئة.");
            Boolean unused = jdbc.queryForObject("SELECT consumed_at IS NULL FROM manager_bootstrap "
                    + "WHERE singleton_id = 1 FOR UPDATE", Boolean.class);
            if (!Boolean.TRUE.equals(unused)) throw new IllegalStateException("تمت تهيئة المدير الأول مسبقاً.");
            Long users = jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Long.class);
            Boolean configured = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM catalog_item "
                    + "WHERE (source_code IS NULL AND (active OR gross_price IS NOT NULL "
                    + "OR version <> 0)) OR (source_code IS NOT NULL AND version > "
                    + "CASE WHEN source_code = 'AA37' THEN 1 ELSE 0 END)) OR EXISTS "
                    + "(SELECT 1 FROM brand_asset) OR EXISTS "
                    + "(SELECT 1 FROM company_settings WHERE version <> 0) OR EXISTS "
                    + "(SELECT 1 FROM application_option WHERE version <> 0) OR EXISTS "
                    + "(SELECT 1 FROM app_role WHERE version <> 0 OR code NOT IN "
                    + "('EMPLOYEE','CASHIER','SYSTEM_MANAGER','TECHNICIAN')) OR EXISTS "
                    + "(SELECT 1 FROM role_permission WHERE version <> 0)", Boolean.class);
            if (users == null || users != 0 || Boolean.TRUE.equals(configured)) {
                throw new IllegalStateException("هذا تثبيت مُعدّ مسبقاً؛ التهيئة الأولية مرفوضة.");
            }
            UUID role = jdbc.queryForObject("SELECT id FROM app_role WHERE code = 'SYSTEM_MANAGER' "
                    + "AND protected = true", UUID.class);
            if (role == null) throw new IllegalStateException("دور مدير النظام غير متاح.");
            UUID user = UUID.randomUUID();
            String hash = passwords.hash(initialCredential);
            jdbc.update("INSERT INTO app_user (id, username, normalized_username, display_name, "
                    + "password_hash, active, must_change_password, temporary_credential_expires_at) "
                    + "VALUES (?, ?, ?, ?, ?, true, true, clock_timestamp() + INTERVAL '24 hours')",
                    user, UsernameNormalizer.trimEdges(username), normalized,
                    displayName.strip(), hash);
            jdbc.update("INSERT INTO user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                    UUID.randomUUID(), user, role);
            jdbc.update("UPDATE manager_bootstrap SET consumed_at = clock_timestamp(), "
                    + "manager_user_id = ? WHERE singleton_id = 1", user);
            return user;
        });
    }
}
