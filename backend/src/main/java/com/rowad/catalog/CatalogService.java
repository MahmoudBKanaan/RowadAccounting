package com.rowad.catalog;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.validation.SafeText;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Catalog query and validated, versioned commands. */
@Service
public class CatalogService {
    private final CatalogRepository repository;
    private final AuthorizationPolicy authorization;
    private final CatalogManageAccess manageAccess;
    private final BusinessMutationInterceptor mutations;
    private final TransactionTemplate transactions;

    public CatalogService(CatalogRepository repository, AuthorizationPolicy authorization,
            CatalogManageAccess manageAccess, BusinessMutationInterceptor mutations,
            PlatformTransactionManager manager) {
        this.repository = repository;
        this.authorization = authorization;
        this.manageAccess = manageAccess;
        this.mutations = mutations;
        this.transactions = new TransactionTemplate(manager);
    }

    public record ItemView(UUID id, String nameAr, UUID categoryId, String categoryCode,
            String categoryNameAr, String kind, String unit, String grossPrice,
            boolean active, long version, String sourceCode, String descriptionAr,
            String materialAr, Integer deliveryHours, String warrantyAr,
            long usageCount, long categoryUsageCount,
            List<OptionView> options) {
        static ItemView from(CatalogRepository.Item item, List<CatalogRepository.Option> options) {
            return new ItemView(item.id(), item.nameAr(), item.categoryId(),
                    item.categoryCode(), item.categoryNameAr(), item.kind().name(),
                    item.unit(), item.grossPrice() == null ? null
                            : item.grossPrice().toPlainString(), item.active(), item.version(),
                    item.sourceCode(), item.descriptionAr(), item.materialAr(),
                    item.deliveryHours(), item.warrantyAr(), item.usageCount(),
                    item.categoryUsageCount(),
                    options.stream().map(option -> new OptionView(option.id(), option.labelAr(),
                            option.priceRule(), option.priceValue().toPlainString(),
                            option.groupKey())).toList());
        }
    }

    public record OptionView(UUID id, String labelAr, String priceRule,
            String priceValue, String groupKey) {}

    public record ItemInput(String nameAr, UUID categoryId, String kind,
            String unit, BigDecimal grossPrice, Boolean active) {}

    public record CategoryView(UUID id, String code, String nameAr) {}

    public List<CategoryView> categories() {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        if (!actor.has("orders.create") && !actor.has("catalog.manage") && !actor.protectedManager()) {
            throw new AccessDeniedException("ليست لديك صلاحية لعرض فئات المنتجات والخدمات.");
        }
        return repository.activeCategories().stream()
                .map(category -> new CategoryView(category.id(), category.code(), category.nameAr()))
                .toList();
    }

    public ApiPage<ItemView> list(int page, int size, String search, boolean includeInactive) {
        return list(page, size, search, includeInactive ? "all" : "active");
    }

    public ApiPage<ItemView> list(int page, int size, String search, String status) {
        if (!List.of("active", "inactive", "all").contains(status)) {
            throw invalid("CATALOG_STATUS_INVALID", "مرشح حالة المنتج أو الخدمة غير صالح.");
        }
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        if (!"active".equals(status)) manageAccess.requireManage();
        if (!actor.has("orders.create") && !actor.protectedManager()
                && !actor.has("catalog.manage")) {
            throw new AccessDeniedException("ليست لديك صلاحية لعرض أسعار المنتجات والخدمات.");
        }
        pagination(page, size);
        String needle = search(search);
        long offset = (long) page * size;
        var rows = switch (status) {
            case "all" -> repository.all(needle, size, offset);
            case "inactive" -> repository.inactive(needle, size, offset);
            default -> repository.selectable(needle, size, offset);
        };
        long count = switch (status) {
            case "all" -> repository.allCount(needle);
            case "inactive" -> repository.inactiveCount(needle);
            default -> repository.selectableCount(needle);
        };
        return new ApiPage<>(rows.stream().map(item -> ItemView.from(item,
                repository.options(item.id()))).toList(), page, size, count);
    }

    public ItemView create(ItemInput input) {
        requireManage();
        Values values = validate(input, false);
        return transactions.execute(status -> {
            mutations.admit();
            requireCategory(values.categoryId());
            UUID id = UUID.randomUUID();
            repository.insert(id, values.name(), values.categoryId(), values.kind(),
                    values.unit(), values.price(), values.active());
            return view(repository.find(id, false));
        });
    }

    public ItemView update(UUID id, long expectedVersion, ItemInput input) {
        requireManage();
        Values values = validate(input, true);
        return transactions.execute(status -> {
            mutations.admit();
            CatalogRepository.Item old = required(id, true);
            if (old.version() != expectedVersion) throw stale();
            requireCategory(values.categoryId());
            if (repository.update(id, expectedVersion, values.name(), values.categoryId(),
                    values.kind(), values.unit(), values.price(), values.active()) != 1) throw stale();
            return view(repository.find(id, false));
        });
    }

    /** DELETE retires linked and seeded items; only unused custom items are hard-deleted. */
    public void retireOrDelete(UUID id, long expectedVersion) {
        requireManage();
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            CatalogRepository.Item old = required(id, true);
            if (old.version() != expectedVersion) throw stale();
            if (repository.referenced(id) || repository.seedItem(id)) {
                if (repository.retire(id, expectedVersion) != 1) throw stale();
            } else if (repository.delete(id, expectedVersion) != 1) throw stale();
        });
    }

    private void requireManage() {
        authorization.currentActor();
        manageAccess.requireManage();
    }

    private ItemView view(CatalogRepository.Item item) {
        return ItemView.from(item, repository.options(item.id()));
    }

    private CatalogRepository.Item required(UUID id, boolean lock) {
        CatalogRepository.Item item = repository.find(id, lock);
        if (item == null) throw BusinessRuleException.notFound("CATALOG_ITEM_NOT_FOUND",
                "لم يتم العثور على المنتج أو الخدمة.");
        return item;
    }

    private void requireCategory(UUID id) {
        CatalogRepository.Category category = repository.category(id);
        if (category == null || !category.active()) {
            throw invalid("CATEGORY_UNAVAILABLE", "فئة المنتج أو الخدمة غير متاحة.");
        }
    }

    private static void pagination(int page, int size) {
        if (page < 0 || page > 1_000_000 || size < 1 || size > 100) {
            throw invalid("PAGE_INVALID", "رقم الصفحة أو حجمها غير صالح.");
        }
    }

    private static String search(String value) {
        String result = value == null ? "" : value.strip();
        if (result.codePointCount(0, result.length()) > 200 || !SafeText.isSafe(result)) {
            throw invalid("SEARCH_INVALID", "عبارة البحث غير صالحة.");
        }
        return result;
    }

    private static Values validate(ItemInput input, boolean replacing) {
        if (input == null) throw invalid("CATALOG_INPUT_REQUIRED", "بيانات المنتج أو الخدمة مطلوبة.");
        if (replacing && input.active() == null) {
            throw invalid("CATALOG_ACTIVE_REQUIRED", "حدد حالة تفعيل المنتج أو الخدمة.");
        }
        String name = text(input.nameAr(), 200, "CATALOG_NAME_INVALID",
                "اسم المنتج أو الخدمة مطلوب وبحد أقصى ٢٠٠ حرف.");
        String unit = text(input.unit(), 50, "CATALOG_UNIT_INVALID",
                "وحدة المنتج أو الخدمة مطلوبة وبحد أقصى ٥٠ حرفاً.");
        if (input.categoryId() == null) throw invalid("CATEGORY_REQUIRED", "اختر فئة المنتج أو الخدمة.");
        CatalogKind kind;
        try { kind = CatalogKind.valueOf(input.kind()); }
        catch (IllegalArgumentException | NullPointerException ex) {
            throw invalid("CATALOG_KIND_INVALID", "نوع المنتج أو الخدمة غير صالح.");
        }
        BigDecimal price = input.grossPrice();
        if (price != null && (price.signum() <= 0 || price.scale() > 2
                || price.compareTo(new BigDecimal("1000000.00")) > 0)) {
            throw invalid("CATALOG_PRICE_INVALID", "السعر الشامل للضريبة يجب أن يكون أكبر من صفر ولا يتجاوز ١٬٠٠٠٬٠٠٠ ر.س بخانتين عشريتين.");
        }
        boolean active = Boolean.TRUE.equals(input.active());
        if (active && price == null) {
            throw invalid("CATALOG_PRICE_REQUIRED", "حدد سعراً صالحاً قبل تفعيل المنتج أو الخدمة.");
        }
        return new Values(name, input.categoryId(), kind, unit, price, active);
    }

    private static String text(String value, int max, String code, String message) {
        String result = value == null ? "" : value.strip();
        if (result.isEmpty() || result.codePointCount(0, result.length()) > max
                || !SafeText.isSafe(result) || result.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid(code, message);
        }
        return result;
    }

    private static BusinessRuleException invalid(String code, String message) {
        return BusinessRuleException.invalidInput(code, message);
    }

    private static BusinessRuleException stale() {
        return BusinessRuleException.conflict("STALE_VERSION", "تغير المنتج أو الخدمة. حدّث القائمة وحاول مجدداً.");
    }

    private record Values(String name, UUID categoryId, CatalogKind kind, String unit,
            BigDecimal price, boolean active) {}
}
