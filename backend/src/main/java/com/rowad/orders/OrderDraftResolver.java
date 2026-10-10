package com.rowad.orders;

import com.rowad.orders.pricing.PricedLine;
import com.rowad.orders.pricing.PricedOrder;
import com.rowad.orders.pricing.PricingModeResolver;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.operations.BusinessRuleException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** No order repository, number allocator, invoice or payment dependency. */
@Service
public class OrderDraftResolver {
    private final PricingModeResolver pricing;

    public OrderDraftResolver(PricingModeResolver pricing) { this.pricing = pricing; }

    public record PreviewLine(int position, UUID catalogItemId, long catalogVersion,
            String nameAr, String unit, String categoryCode, String kind,
            MoneyAmount catalogUnitGross, MoneyAmount appliedUnitGross,
            QuantityAmount quantity, MoneyAmount grossBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount,
            MoneyAmount vatAmount, MoneyAmount grossAfterDiscount,
            int itemCount, java.math.BigDecimal lengthCm,
            java.math.BigDecimal widthCm, int lineDiscountPercent,
            boolean manualPriceUsed, String selectedOptionLabels) {}

    public record PreviewResponse(String pricingMode, int discountPercent,
            List<PreviewLine> lines, MoneyAmount totalBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount,
            MoneyAmount vatAmount, MoneyAmount grossTotal,
            boolean manualReviewRequired) {
        public PreviewResponse { lines = List.copyOf(lines); }
    }

    @Transactional
    public PreviewResponse preview(OrderPreviewRequest request) {
        if (request.items() == null || request.items().stream().anyMatch(java.util.Objects::isNull)) {
            throw BusinessRuleException.invalidInput("ORDER_LINE_INVALID", "بند الطلب غير صالح.");
        }
        if (request.orderId() == null && request.orderVersion() != null
                || request.orderId() != null && request.orderVersion() == null) {
            throw BusinessRuleException.invalidInput("PREVIEW_ORDER_REFERENCE_INVALID",
                    "معاينة التعديل تحتاج معرف الطلب ونسخته معاً.");
        }
        PricingMode mode = PricingMode.valueOf(request.pricingMode());
        List<PricingModeResolver.LineSelection> selections = request.items().stream()
                .map(item -> new PricingModeResolver.LineSelection(item.catalogItemId(),
                        item.savedLineId(), item.catalogVersion(), item.quantity().value(),
                        item.unitPriceGross() == null ? null : item.unitPriceGross().value(),
                        Boolean.TRUE.equals(item.refreshCatalog()),
                        item.configuration())).toList();
        PricingModeResolver.Preview calculated = request.orderId() == null
                ? pricing.forNewOrder(mode, request.discountPercent(), selections)
                : pricing.forEligibleEdit(request.orderId(), request.orderVersion(), mode,
                        request.discountPercent(), selections);
        PricedOrder totals = calculated.totals();
        List<PreviewLine> lines = new ArrayList<>(totals.lines().size());
        for (int index = 0; index < totals.lines().size(); index++) {
            PricedLine line = totals.lines().get(index);
            PricingModeResolver.CatalogSnapshot snapshot = calculated.snapshots().get(index);
            lines.add(new PreviewLine(line.position(), line.catalogItemId(),
                    snapshot.catalogVersion(), snapshot.nameAr(), snapshot.unit(),
                    snapshot.categoryCode(), snapshot.kind().name(),
                    money(line.catalogUnitGross()), money(line.appliedUnitGross()),
                    new QuantityAmount(line.quantity()), money(line.grossBeforeDiscount()),
                    money(line.discountAmount()), money(line.netAmount()),
                    money(line.vatAmount()), money(line.grossAfterDiscount()),
                    line.itemCount(), line.lengthCm(), line.widthCm(),
                    line.lineDiscountPercent(), line.manualPriceUsed(),
                    line.selectedOptionLabels()));
        }
        return new PreviewResponse(mode.name(), totals.discountPercent(), lines,
                money(totals.totalBeforeDiscount()), money(totals.discountAmount()),
                money(totals.netAmount()), money(totals.vatAmount()),
                money(totals.grossTotal()), totals.mode() == PricingMode.MANUAL
                        || totals.lines().stream().anyMatch(PricedLine::manualPriceUsed));
    }

    private static MoneyAmount money(java.math.BigDecimal value) {
        return new MoneyAmount(value);
    }
}
