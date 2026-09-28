package com.rowad.identity;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Role metadata and grants are explicit manager commands, not a capability registry. */
@Service
public final class RoleAdminService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AuthorizationPolicy authorization;
    private final IdentityAdministrationService identityChanges;
    private final BusinessMutationInterceptor mutations;
    private final AdministrationSafetyService safety;

    public RoleAdminService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            AuthorizationPolicy authorization, IdentityAdministrationService identityChanges,
            BusinessMutationInterceptor mutations, AdministrationSafetyService safety) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.authorization = authorization;
        this.identityChanges = identityChanges;
        this.mutations = mutations;
        this.safety = safety;
    }

    public record RoleView(UUID id, String code, String nameAr, String descriptionAr,
            boolean protectedRole, List<String> permissionKeys, long assignedUsers, long version) {}
    public record PermissionView(String key, String nameAr, String descriptionAr,
            boolean protectedScope) {}
    public record CreateRole(String code, String nameAr, String descriptionAr,
            List<String> permissionKeys) {}
    public record UpdateRole(String nameAr, String descriptionAr,
            List<String> permissionKeys) {}

    public List<RoleView> list() {
        manager();
        return jdbc.query("SELECT id,code,name_ar,description_ar,protected,version "
                + "FROM app_role ORDER BY protected DESC,name_ar,code", (row, index) -> fromRow(row));
    }

    public List<PermissionView> permissions() {
        manager();
        return jdbc.query("SELECT permission_key,name_ar,description_ar,protected_scope "
                + "FROM permission ORDER BY permission_key", (row, index) ->
                new PermissionView(row.getString(1), row.getString(2), row.getString(3),
                        row.getBoolean(4))).stream()
                .filter(item -> ImplementedPermissions.KEYS.contains(item.key())).toList();
    }

    public RoleView create(CreateRole input) {
        manager();
        if (input == null) throw invalid("ROLE_INPUT_REQUIRED", "بيانات الدور مطلوبة.");
        String code = code(input.code());
        String name = name(input.nameAr());
        String description = description(input.descriptionAr());
        Set<String> grants = grants(input.permissionKeys());
        if (grants.contains("refunds.confirm")) throw refundManagerOnly();
        if (grants.contains("orders.review")) throw reviewManagerOnly();
        if (grants.contains("complaints.read")) throw BusinessRuleException.conflict(
                "COMPLAINT_MANAGER_ONLY", "صلاحية عرض الشكاوى محصورة بدور مدير النظام المحمي.");
        try {
            return transactions.execute(status -> {
                mutations.admit();
                UUID managerRole = safety.lockAndAuthorize("roles.manage");
                UUID id = UUID.randomUUID();
                jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) "
                        + "VALUES (?,?,?,?,false)", id, code, name, description);
                identityChanges.replaceRoleGrantsLocked(id, grants, managerRole);
                return view(id);
            });
        } catch (DuplicateKeyException duplicate) {
            throw BusinessRuleException.conflict("ROLE_CODE_TAKEN", "رمز الدور مستخدم مسبقاً.");
        }
    }

    public RoleView update(UUID id, long expectedVersion, UpdateRole input) {
        manager();
        if (input == null) throw invalid("ROLE_INPUT_REQUIRED", "بيانات الدور مطلوبة.");
        String name = name(input.nameAr());
        String description = description(input.descriptionAr());
        Set<String> grants = grants(input.permissionKeys());
        return transactions.execute(status -> {
            mutations.admit();
            UUID managerRole = safety.lockAndAuthorize("roles.manage");
            RoleView before = lockedView(id);
            if (before.version() != expectedVersion) throw stale();
            boolean grantChanged = identityChanges.replaceRoleGrantsLocked(id, grants, managerRole);
            boolean metadataChanged = !name.equals(before.nameAr())
                    || !description.equals(before.descriptionAr());
            if (metadataChanged || grantChanged) jdbc.update("UPDATE app_role SET name_ar = ?, "
                    + "description_ar = ?, version = version + 1 WHERE id = ?",
                    name, description, id);
            return view(id);
        });
    }

    public void delete(UUID id, long expectedVersion) {
        manager();
        try {
            transactions.executeWithoutResult(status -> {
                mutations.admit();
                UUID managerRole = safety.lockAndAuthorize("roles.manage");
                RoleView target = lockedView(id);
                if (target.version() != expectedVersion) throw stale();
                if (target.protectedRole() || managerRole.equals(id)) throw BusinessRuleException.conflict(
                        "PROTECTED_ROLE", "لا يمكن حذف دور مدير النظام المحمي.");
                safety.requireRoleUnassigned(id);
                jdbc.update("DELETE FROM app_role WHERE id = ?", id);
            });
        } catch (DataIntegrityViolationException assignedDuringDelete) {
            throw assigned();
        }
    }

    private RoleView lockedView(UUID id) {
        List<RoleView> rows = jdbc.query("SELECT id,code,name_ar,description_ar,protected,version "
                + "FROM app_role WHERE id = ? FOR UPDATE", (row, index) -> fromRow(row), id);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    private RoleView view(UUID id) {
        return jdbc.queryForObject("SELECT id,code,name_ar,description_ar,protected,version "
                + "FROM app_role WHERE id = ?", (row, index) -> fromRow(row), id);
    }

    private RoleView fromRow(ResultSet row) throws SQLException {
        UUID id = row.getObject(1, UUID.class);
        List<String> keys = jdbc.query("SELECT permission_key FROM role_permission WHERE role_id = ? "
                + "ORDER BY permission_key", (grant, index) -> grant.getString(1), id);
        Long assigned = jdbc.queryForObject("SELECT count(*) FROM user_role WHERE role_id = ?",
                Long.class, id);
        return new RoleView(id, row.getString(2), row.getString(3), row.getString(4),
                row.getBoolean(5), keys, assigned == null ? 0 : assigned, row.getLong(6));
    }

    private void manager() {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "roles.manage");
    }

    private static String code(String value) {
        if (value == null || !value.matches("[A-Z][A-Z0-9_]{2,63}"))
            throw invalid("ROLE_CODE_INVALID", "رمز الدور يجب أن يتكون من ٣ إلى ٦٤ حرفاً إنجليزياً كبيراً أو رقماً أو _.");
        return value;
    }

    private static String name(String value) {
        if (value == null || value.strip().isEmpty()
                || value.strip().codePointCount(0, value.strip().length()) > 200)
            throw invalid("ROLE_NAME_INVALID", "اسم الدور مطلوب وبحد أقصى ٢٠٠ حرف.");
        String result = value.strip();
        if (result.codePoints().anyMatch(Character::isISOControl))
            throw invalid("ROLE_NAME_INVALID", "اسم الدور يحتوي على رموز غير مسموحة.");
        return result;
    }

    private static String description(String value) {
        String result = value == null ? "" : value.strip();
        if (result.codePointCount(0, result.length()) > 1000
                || result.codePoints().anyMatch(Character::isISOControl))
            throw invalid("ROLE_DESCRIPTION_INVALID", "وصف الدور يجب ألا يتجاوز ١٠٠٠ حرف.");
        return result;
    }

    private static Set<String> grants(List<String> values) {
        if (values == null || values.stream().anyMatch(java.util.Objects::isNull)
                || Set.copyOf(values).size() != values.size()
                || !ImplementedPermissions.KEYS.containsAll(values))
            throw invalid("PERMISSIONS_INVALID", "اختر صلاحيات منفذة فقط دون تكرار.");
        return Set.copyOf(values);
    }

    private static BusinessRuleException invalid(String code, String message) {
        return BusinessRuleException.invalidInput(code, message);
    }

    private static BusinessRuleException stale() {
        return BusinessRuleException.conflict("STALE_VERSION", "تغير الدور. حدّث القائمة وحاول مجدداً.");
    }

    private static BusinessRuleException missing() {
        return BusinessRuleException.notFound("ROLE_NOT_FOUND", "لم يتم العثور على الدور.");
    }

    private static BusinessRuleException assigned() {
        return BusinessRuleException.conflict("ROLE_ASSIGNED", "أزل تعيين الدور من المستخدمين أولاً.");
    }

    private static BusinessRuleException refundManagerOnly() {
        return BusinessRuleException.conflict("REFUND_MANAGER_ONLY",
                "صلاحية الاسترداد محصورة بدور مدير النظام المحمي.");
    }

    private static BusinessRuleException reviewManagerOnly() {
        return BusinessRuleException.conflict("REVIEW_MANAGER_ONLY",
                "صلاحية مراجعة الأسعار محصورة بدور مدير النظام المحمي.");
    }
}
