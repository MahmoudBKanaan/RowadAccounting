package com.rowad.identity;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit, versioned staff commands; never exposes credential hashes. */
@Service
public final class UserAdminService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AuthorizationPolicy authorization;
    private final IdentityAdministrationService identityChanges;
    private final PasswordResetService resets;
    private final PasswordService passwords;
    private final SessionRevocationService revocations;
    private final BusinessMutationInterceptor mutations;
    private final AdministrationSafetyService safety;

    public UserAdminService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            AuthorizationPolicy authorization, IdentityAdministrationService identityChanges,
            PasswordResetService resets, PasswordService passwords,
            SessionRevocationService revocations, BusinessMutationInterceptor mutations,
            AdministrationSafetyService safety) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.authorization = authorization;
        this.identityChanges = identityChanges;
        this.resets = resets;
        this.passwords = passwords;
        this.revocations = revocations;
        this.mutations = mutations;
        this.safety = safety;
    }

    public record UserView(UUID id, String username, String displayName, boolean active,
            boolean mustChangePassword, List<UUID> roleIds, long version,
            Instant createdAt, Instant updatedAt) {}
    public record UserPage(List<UserView> items, int page, int size, long totalElements) {}
    public record CreateUser(String username, String displayName, List<UUID> roleIds) {}
    public record PatchUser(String username, String displayName, Boolean active,
            List<UUID> roleIds) {}
    public record UserResult(UserView user, String temporaryPassword, Instant expiresAt) {}

    public UserPage list(int page, int size, String search) {
        manager(false);
        if (page < 0 || page > 1_000_000 || size < 1 || size > 100) {
            throw BusinessRuleException.invalidInput("PAGE_INVALID",
                    "رقم الصفحة أو حجمها غير صالح.");
        }
        String needle = search == null ? "" : search.strip();
        if (needle.codePointCount(0, needle.length()) > 200) {
            throw BusinessRuleException.invalidInput("SEARCH_TOO_LONG",
                    "عبارة البحث طويلة جداً.");
        }
        String where = " WHERE ? = '' OR position(lower(?) in lower(username || ' ' || display_name)) > 0";
        Long total = jdbc.queryForObject("SELECT count(*) FROM app_user" + where,
                Long.class, needle, needle);
        List<UserView> items = jdbc.query("SELECT id,username,display_name,active,"
                + "must_change_password,version,created_at,updated_at FROM app_user"
                + where + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                (row, index) -> fromRow(row), needle, needle, size, (long) page * size);
        return new UserPage(items, page, size, total == null ? 0 : total);
    }

    public UserResult create(CreateUser input) {
        manager(true);
        if (input == null) throw invalid("USER_INPUT_REQUIRED", "بيانات المستخدم مطلوبة.");
        String normalized = normalizeUsername(input.username());
        String display = displayName(input.displayName());
        Set<UUID> roleIds = roles(input.roleIds());
        return transactions.execute(status -> {
            mutations.admit();
            UUID managerRole = safety.lockAndAuthorize("users.manage", "roles.manage");
            safety.checkNewUserRoles(roleIds, managerRole);
            if (usernameExists(normalized, null)) throw usernameTaken();
            UUID id = UUID.randomUUID();
            String placeholderHash = passwords.hash(("Aa1" + UUID.randomUUID()).toCharArray());
            jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                    + "password_hash,active,must_change_password) VALUES (?,?,?,?,?,true,true)",
                    id, UsernameNormalizer.trimEdges(input.username()), normalized, display,
                    placeholderHash);
            for (UUID roleId : roleIds) {
                requireRole(roleId);
                jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                        UUID.randomUUID(), id, roleId);
            }
            PasswordResetService.ResetCredential credential = resets.reset(id);
            return new UserResult(view(id), credential.temporaryPassword(), credential.expiresAt());
        });
    }

    public UserResult patch(UUID id, long expectedVersion, PatchUser input) {
        manager(input != null && input.roleIds() != null);
        if (input == null) throw invalid("USER_INPUT_REQUIRED", "بيانات التعديل مطلوبة.");
        String normalized = input.username() == null ? null : normalizeUsername(input.username());
        String display = input.displayName() == null ? null : displayName(input.displayName());
        Set<UUID> requestedRoles = input.roleIds() == null ? null : roles(input.roleIds());
        return transactions.execute(status -> {
            mutations.admit();
            UUID managerRole = requestedRoles != null
                    ? safety.lockAndAuthorize("users.manage", "roles.manage")
                    : safety.lockAndAuthorize("users.manage");
            AuthorizationPolicy.Actor actor = authorization.currentActor();
            UserView before = lockedView(id);
            if (before.version() != expectedVersion) throw stale();
            boolean nameChanged = normalized != null
                    && !UsernameNormalizer.trimEdges(input.username()).equals(before.username());
            boolean displayChanged = display != null && !display.equals(before.displayName());
            boolean activeChanged = input.active() != null && input.active() != before.active();
            if (nameChanged && usernameExists(normalized, id)) throw usernameTaken();
            if (activeChanged && !input.active()) {
                safety.checkCanDeactivate(id, managerRole, false);
            }
            boolean roleChanged = requestedRoles != null && identityChanges.replaceUserRolesLocked(
                    id, requestedRoles, managerRole, before.active());
            if (activeChanged && input.active() && view(id).roleIds().isEmpty()) {
                throw invalid("ROLES_REQUIRED", "اختر دوراً واحداً على الأقل قبل تفعيل الحساب.");
            }
            if (nameChanged || displayChanged || activeChanged) {
                jdbc.update("UPDATE app_user SET username = ?, normalized_username = ?, "
                        + "display_name = ?, active = ?, updated_at = clock_timestamp() WHERE id = ?",
                        nameChanged ? UsernameNormalizer.trimEdges(input.username()) : before.username(),
                        nameChanged ? normalized : UsernameNormalizer.normalize(before.username()),
                        displayChanged ? display : before.displayName(),
                        activeChanged ? input.active() : before.active(), id);
            }
            if (!(nameChanged || displayChanged || activeChanged || roleChanged)) {
                return new UserResult(before, null, null);
            }
            PasswordResetService.ResetCredential credential = null;
            if (activeChanged && input.active()) {
                if (actor.id().equals(id)) throw invalid("SELF_REACTIVATION",
                        "لا يمكن إعادة تفعيل حسابك من هذه الجلسة.");
                credential = resets.reset(id);
            } else {
                revocations.revoke(id);
            }
            return new UserResult(view(id), credential == null ? null : credential.temporaryPassword(),
                    credential == null ? null : credential.expiresAt());
        });
    }

    /** Deletes only unused identities; referenced identities become inactive. */
    public void deleteOrDeactivate(UUID id, long expectedVersion) {
        manager(false);
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            UUID managerRole = safety.lockAndAuthorize("users.manage");
            UserView target = lockedView(id);
            if (target.version() != expectedVersion) throw stale();
            if (target.active()) safety.checkCanDeactivate(id, managerRole, false);
            if (safeToDelete(id)) {
                revocations.revoke(id);
                jdbc.update("DELETE FROM app_user WHERE id = ?", id);
            } else if (target.active()) {
                jdbc.update("UPDATE app_user SET active = false WHERE id = ?", id);
                revocations.revoke(id);
            }
        });
    }

    private UserView lockedView(UUID id) {
        List<UserView> rows = jdbc.query("SELECT id,username,display_name,active,"
                + "must_change_password,version,created_at,updated_at FROM app_user "
                + "WHERE id = ? FOR UPDATE", (row, index) -> fromRow(row), id);
        if (rows.isEmpty()) throw BusinessRuleException.notFound("USER_NOT_FOUND",
                "لم يتم العثور على المستخدم.");
        return rows.getFirst();
    }

    private UserView view(UUID id) {
        return jdbc.queryForObject("SELECT id,username,display_name,active,"
                + "must_change_password,version,created_at,updated_at FROM app_user WHERE id = ?",
                (row, index) -> fromRow(row), id);
    }

    private UserView fromRow(ResultSet row) throws SQLException {
        UUID id = row.getObject(1, UUID.class);
        List<UUID> roleIds = jdbc.query("SELECT role_id FROM user_role WHERE user_id = ? "
                + "ORDER BY role_id", (item, index) -> item.getObject(1, UUID.class), id);
        return new UserView(id, row.getString(2), row.getString(3), row.getBoolean(4),
                row.getBoolean(5), roleIds, row.getLong(6), row.getTimestamp(7).toInstant(),
                row.getTimestamp(8).toInstant());
    }

    private AuthorizationPolicy.Actor manager(boolean roleGrant) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        authorization.requireProtectedManagerGrant(actor, "users.manage");
        if (roleGrant) authorization.requireProtectedManagerGrant(actor, "roles.manage");
        return actor;
    }

    private static String normalizeUsername(String username) {
        try { return UsernameNormalizer.normalize(username); }
        catch (IllegalArgumentException invalid) {
            throw invalid("USERNAME_INVALID", "اسم المستخدم غير صالح؛ استخدم ٣ إلى ٦٤ حرفاً أو رقماً ورموز . _ - فقط.");
        }
    }

    private static String displayName(String name) {
        if (name == null) throw invalid("DISPLAY_NAME_REQUIRED", "اسم العرض مطلوب.");
        String value = name.strip();
        int count = value.codePointCount(0, value.length());
        if (count < 1 || count > 200 || value.codePoints().anyMatch(
                point -> Character.isISOControl(point) || Character.getType(point) == Character.FORMAT)) {
            throw invalid("DISPLAY_NAME_INVALID", "اسم العرض يجب أن يتكون من ١ إلى ٢٠٠ حرف دون رموز تحكم.");
        }
        return value;
    }

    private static Set<UUID> roles(List<UUID> requested) {
        if (requested == null || requested.isEmpty() || requested.stream().anyMatch(java.util.Objects::isNull)
                || Set.copyOf(requested).size() != requested.size()) {
            throw invalid("ROLES_REQUIRED", "اختر دوراً واحداً على الأقل دون تكرار.");
        }
        return Set.copyOf(requested);
    }

    private void requireRole(UUID roleId) {
        Boolean exists = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM app_role WHERE id = ?)",
                Boolean.class, roleId);
        if (!Boolean.TRUE.equals(exists)) throw invalid("UNKNOWN_ROLE", "أحد الأدوار المحددة غير موجود.");
    }

    private boolean usernameExists(String normalized, UUID exceptId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM app_user "
                + "WHERE normalized_username = ? AND (?::uuid IS NULL OR id <> ?::uuid))",
                Boolean.class, normalized, exceptId, exceptId));
    }

    private boolean safeToDelete(UUID id) {
        return !Boolean.TRUE.equals(jdbc.queryForObject("SELECT "
                + "EXISTS (SELECT 1 FROM manager_bootstrap WHERE manager_user_id = ?) OR "
                + "EXISTS (SELECT 1 FROM sales_order WHERE created_by = ?) OR "
                + "EXISTS (SELECT 1 FROM invoice WHERE issued_by = ?) OR "
                + "EXISTS (SELECT 1 FROM order_payment WHERE confirmed_by = ?) OR "
                + "EXISTS (SELECT 1 FROM order_refund WHERE confirmed_by = ?) OR "
                + "EXISTS (SELECT 1 FROM receipt WHERE issued_by = ?) OR "
                + "EXISTS (SELECT 1 FROM production_task WHERE created_by = ? "
                + "OR assigned_technician_id = ?) OR "
                + "EXISTS (SELECT 1 FROM file_object WHERE uploader_id = ?) OR "
                + "EXISTS (SELECT 1 FROM temporary_upload WHERE uploader_id = ?) OR "
                + "EXISTS (SELECT 1 FROM domain_event WHERE owner_user_id = ? "
                + "OR recipient_user_id = ?) OR "
                + "EXISTS (SELECT 1 FROM report_job WHERE requester_id = ?) OR "
                + "EXISTS (SELECT 1 FROM idempotency_record WHERE actor_user_id = ?)",
                Boolean.class, id, id, id, id, id, id, id, id, id, id, id, id, id, id));
    }

    private static BusinessRuleException usernameTaken() {
        return BusinessRuleException.conflict("USERNAME_TAKEN", "اسم المستخدم مستخدم مسبقاً.");
    }

    private static BusinessRuleException stale() {
        return BusinessRuleException.conflict("STALE_VERSION", "تغيرت بيانات المستخدم. حدّث القائمة وحاول مجدداً.");
    }

    private static BusinessRuleException invalid(String code, String message) {
        return BusinessRuleException.invalidInput(code, message);
    }
}
