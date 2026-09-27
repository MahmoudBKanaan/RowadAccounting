package com.rowad.orders.pricing;

import com.rowad.catalog.CatalogKind;
import com.rowad.catalog.CatalogRepository;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyCommandGuard;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderLineSnapshotService;
import com.rowad.orders.OrderPolicy;
import com.rowad.orders.OrderLineConfiguration;
import com.rowad.orders.PricingMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Resolves untrusted line selections into verified snapshots and pure-calculator inputs. */
@Service
public class PricingModeResolver {
    private final CatalogRepository catalog;
    private final OrderLineSnapshotService snapshots;
    private final AuthorizationPolicy authorization;
    private final PolicyCommandGuard commands;
    private final BusinessMutationInterceptor mutations;
    private final JdbcTemplate jdbc;
    private final OrderPricingService pricing = new OrderPricingService();
    private final ConfiguredOrderPricing configuredPricing;

    public PricingModeResolver(CatalogRepository catalog, OrderLineSnapshotService snapshots,
            AuthorizationPolicy authorization, PolicyCommandGuard commands,
            BusinessMutationInterceptor mutations, JdbcTemplate jdbc,
            ConfiguredOrderPricing configuredPricing) {
        this.catalog = catalog;
        this.snapshots = snapshots;
        this.authorization = authorization;
        this.commands = commands;
        this.mutations = mutations;
        this.jdbc = jdbc;
        this.configuredPricing = configuredPricing;
    }

    /** A saved line is never silently refreshed; only refreshCatalog requests current catalog data. */
    public record LineSelection(UUID catalogItemId, UUID savedLineId,
            Long expectedCatalogVersion, BigDecimal quantity, BigDecimal unitPriceGross,
            boolean refreshCatalog, OrderLineConfiguration configuration) {
        public LineSelection(UUID catalogItemId, UUID savedLineId,
                Long expectedCatalogVersion, BigDecimal quantity, BigDecimal unitPriceGross,
                boolean refreshCatalog) {
            this(catalogItemId, savedLineId, expectedCatalogVersion, quantity,
                    unitPriceGross, refreshCatalog, null);
        }
    }

    public record CatalogSnapshot(UUID catalogItemId, Long catalogVersion, UUID categoryId,
            String categoryCode, String categoryNameAr, CatalogKind kind, String nameAr,
            String unit, BigDecimal catalogPriceGross) {}

    public record Preview(PricedOrder totals, List<CatalogSnapshot> snapshots) {
        public Preview { snapshots = List.copyOf(snapshots); }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Preview forNewOrder(PricingMode mode, int discountPercent,
            List<LineSelection> lines) {
        mutations.admit();
        authorization.requireGrant(authorization.currentActor(), "orders.create");
        return resolve(null, 0, mode, discountPercent, lines);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Preview forEligibleEdit(UUID orderId, long expectedOrderVersion, PricingMode mode,
            int discountPercent, List<LineSelection> lines) {
        mutations.admit();
        commands.requireOrder(orderId, OrderPolicy.Action.UPDATE, expectedOrderVersion);
        return resolve(orderId, expectedOrderVersion, mode, discountPercent, lines);
    }

    /** Explicit UI mode switch drops incompatible values before calculating a new preview. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Preview switchModeForEligibleEdit(UUID orderId, long expectedOrderVersion,
            PricingMode target, int catalogDiscountPercent, List<LineSelection> lines) {
        if (lines == null) return forEligibleEdit(orderId, expectedOrderVersion,
                target, target == PricingMode.MANUAL ? 0 : catalogDiscountPercent, null);
        List<LineSelection> normalized = lines.stream().map(line -> line == null ? null
                : new LineSelection(line.catalogItemId(), line.savedLineId(),
                        line.expectedCatalogVersion(), line.quantity(),
                        target == PricingMode.CATALOG ? null : line.unitPriceGross(),
                        line.refreshCatalog(), line.configuration())).toList();
        return forEligibleEdit(orderId, expectedOrderVersion, target,
                target == PricingMode.MANUAL ? 0 : catalogDiscountPercent, normalized);
    }

    private Preview resolve(UUID orderId, long expectedOrderVersion, PricingMode mode,
            int discountPercent, List<LineSelection> lines) {
        if (mode == null || lines == null || lines.isEmpty() || lines.size() > 100) {
            throw BusinessRuleException.invalidInput("PRICING_LINE_COUNT",
                    "اختر طريقة التسعير وبنداً واحداً إلى ١٠٠ بند.");
        }
        if (mode == PricingMode.MANUAL && discountPercent != 0
                || mode == PricingMode.CATALOG
                && !List.of(0, 5, 10).contains(discountPercent)) {
            throw BusinessRuleException.invalidInput("PRICING_DISCOUNT_INVALID",
                    "لا يجتمع التسعير اليدوي مع الخصم؛ خصم الكتالوج المسموح ٠ أو ٥ أو ١٠٪.");
        }
        boolean configured = lines.stream().anyMatch(line -> line != null
                && line.configuration() != null);
        if (configured && (mode != PricingMode.CATALOG
                || lines.stream().anyMatch(line -> line == null
                        || line.configuration() == null || line.unitPriceGross() != null))) {
            throw BusinessRuleException.invalidInput("CONFIGURED_ORDER_INVALID",
                    "استخدم مواصفات كل بند في وضع الكتالوج.");
        }
        List<CatalogSnapshot> selected = new ArrayList<>(lines.size());
        List<PricingInput.Line> inputs = new ArrayList<>(lines.size());
        Set<UUID> savedIds = new HashSet<>();
        for (LineSelection line : lines) {
            if (line == null || line.catalogItemId() == null) {
                throw BusinessRuleException.invalidInput("PRICING_CATALOG_REFERENCE_REQUIRED",
                        "كل بند يحتاج مرجع منتج أو خدمة من الكتالوج.");
            }
            if (mode == PricingMode.CATALOG && line.unitPriceGross() != null) {
                throw BusinessRuleException.invalidInput("CATALOG_PRICE_OVERRIDE",
                        "لا يمكن تعديل سعر الكتالوج في هذا الوضع.");
            }
            if (mode == PricingMode.MANUAL && line.unitPriceGross() == null) {
                throw BusinessRuleException.invalidInput("MANUAL_PRICE_REQUIRED",
                        "أدخل سعر وحدة موجباً لكل بند في التسعير اليدوي.");
            }
            CatalogSnapshot snapshot;
            if (line.savedLineId() != null) {
                if (orderId == null || !savedIds.add(line.savedLineId())) {
                    throw BusinessRuleException.invalidInput("SAVED_LINE_INVALID",
                            "مرجع البند المحفوظ غير صالح أو مكرر.");
                }
                snapshot = saved(orderId, line.savedLineId());
                if (!snapshot.catalogItemId().equals(line.catalogItemId())) {
                    throw BusinessRuleException.invalidInput("SAVED_LINE_MISMATCH",
                            "لا يمكن تغيير مرجع منتج البند المحفوظ.");
                }
                if (line.refreshCatalog()) {
                    snapshot = from(snapshots.captureForEligibleRefresh(orderId,
                            line.savedLineId(), expectedOrderVersion,
                            requiredVersion(line.expectedCatalogVersion())));
                } else if (line.expectedCatalogVersion() != null) {
                    throw BusinessRuleException.invalidInput("UNREQUESTED_CATALOG_VERSION",
                            "نسخة الكتالوج تُرسل فقط عند تحديث البند صراحةً.");
                }
            } else {
                if (line.refreshCatalog()) {
                    throw BusinessRuleException.invalidInput("SAVED_LINE_INVALID",
                            "تحديث الكتالوج يتطلب بنداً محفوظاً.");
                }
                long expected = requiredVersion(line.expectedCatalogVersion());
                snapshot = orderId == null
                        ? from(snapshots.captureForNewLine(line.catalogItemId(), expected))
                        : current(line.catalogItemId(), expected);
            }
            selected.add(snapshot);
            inputs.add(new PricingInput.Line(snapshot.catalogItemId(),
                    snapshot.catalogPriceGross(), line.unitPriceGross(), line.quantity()));
        }
        try {
            if (configured) {
                List<ConfiguredOrderPricing.Selection> configuredLines = new ArrayList<>();
                for (int index = 0; index < lines.size(); index++) {
                    var snapshot = selected.get(index);
                    var line = lines.get(index);
                    configuredLines.add(new ConfiguredOrderPricing.Selection(
                            snapshot.catalogItemId(), snapshot.unit(),
                            snapshot.catalogPriceGross(), line.quantity(),
                            line.configuration()));
                }
                return new Preview(configuredPricing.price(configuredLines, discountPercent), selected);
            }
            return new Preview(pricing.price(new PricingInput(mode, discountPercent, inputs)), selected);
        } catch (PricingException failure) {
            throw BusinessRuleException.invalidInput(failure.code(), failure.getMessage());
        }
    }

    private CatalogSnapshot saved(UUID orderId, UUID lineId) {
        List<CatalogSnapshot> rows = jdbc.query("SELECT catalog_item_id,catalog_version_snapshot,"
                + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot FROM order_line "
                + "WHERE order_id=? AND id=? FOR UPDATE", (row, index) -> new CatalogSnapshot(
                        row.getObject(1, UUID.class), row.getObject(2, Long.class),
                        row.getObject(3, UUID.class), row.getString(4), row.getString(5),
                        CatalogKind.valueOf(row.getString(6)), row.getString(7),
                        row.getString(8), row.getBigDecimal(9)), orderId, lineId);
        if (rows.isEmpty()) throw BusinessRuleException.notFound("ORDER_LINE_NOT_FOUND",
                "لم يتم العثور على بند الطلب المطلوب.");
        return rows.getFirst();
    }

    private CatalogSnapshot current(UUID itemId, long expectedVersion) {
        CatalogRepository.Item item = catalog.lockSelectableForSnapshot(itemId);
        if (item == null) throw BusinessRuleException.conflict("CATALOG_ITEM_UNAVAILABLE",
                "لم يعد المنتج أو الخدمة متاحاً للطلب. حدّث قائمة المنتجات.");
        if (item.version() != expectedVersion) {
            throw BusinessRuleException.conflict("CATALOG_PRICE_CHANGED",
                    "تغير سعر المنتج أو نسخته. حدّث قائمة المنتجات قبل الحفظ.");
        }
        return new CatalogSnapshot(item.id(), item.version(), item.categoryId(),
                item.categoryCode(), item.categoryNameAr(), item.kind(), item.nameAr(),
                item.unit(), item.grossPrice());
    }

    private static CatalogSnapshot from(OrderLineSnapshotService.Snapshot snapshot) {
        return new CatalogSnapshot(snapshot.catalogItemId(), snapshot.catalogVersion(),
                snapshot.categoryId(), snapshot.categoryCode(), snapshot.categoryNameAr(),
                snapshot.kind(), snapshot.nameAr(), snapshot.unit(),
                snapshot.catalogPriceGross());
    }

    private static long requiredVersion(Long version) {
        if (version == null || version < 0) throw BusinessRuleException.invalidInput(
                "CATALOG_REFERENCE_INVALID", "نسخة المنتج أو الخدمة غير صالحة.");
        return version;
    }
}
