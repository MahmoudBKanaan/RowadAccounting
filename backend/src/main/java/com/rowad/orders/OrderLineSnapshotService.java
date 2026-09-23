package com.rowad.orders;

import com.rowad.catalog.CatalogKind;
import com.rowad.catalog.CatalogRepository;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyCommandGuard;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Verified sale-time catalog values; caller persists them in its order transaction. */
@Service
public class OrderLineSnapshotService {
    private final CatalogRepository catalog;
    private final AuthorizationPolicy authorization;
    private final PolicyCommandGuard commandGuard;
    private final BusinessMutationInterceptor mutations;
    private final JdbcTemplate jdbc;

    public OrderLineSnapshotService(CatalogRepository catalog, AuthorizationPolicy authorization,
            PolicyCommandGuard commandGuard, BusinessMutationInterceptor mutations,
            JdbcTemplate jdbc) {
        this.catalog = catalog;
        this.authorization = authorization;
        this.commandGuard = commandGuard;
        this.mutations = mutations;
        this.jdbc = jdbc;
    }

    public record Snapshot(UUID catalogItemId, long catalogVersion, UUID categoryId,
            String categoryCode, String categoryNameAr, CatalogKind kind,
            String nameAr, String unit, BigDecimal catalogPriceGross) {}

    /** Used only while the containing order-create transaction is writing its lines. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Snapshot captureForNewLine(UUID catalogItemId, long expectedCatalogVersion) {
        mutations.admit();
        authorization.requireGrant(authorization.currentActor(), "orders.create");
        return capture(catalogItemId, expectedCatalogVersion, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Snapshot captureForNewLine(UUID catalogItemId, long expectedCatalogVersion,
            BigDecimal expectedCatalogPriceGross) {
        mutations.admit();
        authorization.requireGrant(authorization.currentActor(), "orders.create");
        return capture(catalogItemId, expectedCatalogVersion, expectedCatalogPriceGross);
    }

    /**
     * Validates an explicit refresh request against the locked eligible draft.
     * The future order-update command must recalculate and persist the entire
     * order atomically; this method never silently changes an existing line.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Snapshot captureForEligibleRefresh(UUID orderId, UUID lineId,
            long expectedOrderVersion, long expectedCatalogVersion) {
        return captureForEligibleRefresh(orderId, lineId, expectedOrderVersion,
                expectedCatalogVersion, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Snapshot captureForEligibleRefresh(UUID orderId, UUID lineId,
            long expectedOrderVersion, long expectedCatalogVersion,
            BigDecimal expectedCatalogPriceGross) {
        mutations.admit();
        commandGuard.requireOrder(orderId, OrderPolicy.Action.UPDATE, expectedOrderVersion);
        List<UUID> items = jdbc.query("SELECT catalog_item_id FROM order_line "
                + "WHERE id=? AND order_id=? FOR UPDATE",
                (row, index) -> row.getObject(1, UUID.class), lineId, orderId);
        if (items.isEmpty()) {
            throw BusinessRuleException.notFound("ORDER_LINE_NOT_FOUND",
                    "لم يتم العثور على بند الطلب المطلوب.");
        }
        return capture(items.getFirst(), expectedCatalogVersion, expectedCatalogPriceGross);
    }

    private Snapshot capture(UUID catalogItemId, long expectedCatalogVersion,
            BigDecimal expectedCatalogPriceGross) {
        if (catalogItemId == null || expectedCatalogVersion < 0
                || (expectedCatalogPriceGross != null && (expectedCatalogPriceGross.signum() <= 0
                || expectedCatalogPriceGross.scale() > 2))) {
            throw BusinessRuleException.invalidInput("CATALOG_REFERENCE_INVALID",
                    "مرجع المنتج أو سعره المتوقع غير صالح.");
        }
        CatalogRepository.Item current = catalog.lockSelectableForSnapshot(catalogItemId);
        if (current == null) {
            throw BusinessRuleException.conflict("CATALOG_ITEM_UNAVAILABLE",
                    "لم يعد المنتج أو الخدمة متاحاً للطلب. حدّث قائمة المنتجات.");
        }
        if (current.version() != expectedCatalogVersion
                || (expectedCatalogPriceGross != null
                && current.grossPrice().compareTo(expectedCatalogPriceGross) != 0)) {
            throw BusinessRuleException.conflict("CATALOG_PRICE_CHANGED",
                    "تغير سعر المنتج أو نسخته. حدّث قائمة المنتجات قبل الحفظ.");
        }
        return new Snapshot(current.id(), current.version(), current.categoryId(),
                current.categoryCode(), current.categoryNameAr(), current.kind(),
                current.nameAr(), current.unit(), current.grossPrice());
    }
}
