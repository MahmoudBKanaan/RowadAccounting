package com.rowad.documents;

import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Persisted commercial values supplied under the order lock, never live catalog values. */
public record OrderDocumentInput(UUID orderId, String orderNumber, String creatorDisplayName,
        Instant createdAt, String customerName, String customerPhone,
        String buyerVatNumber, String buyerAddress, List<Line> lines,
        MoneyAmount totalBeforeDiscount, MoneyAmount discountAmount,
        MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossTotal,
        String billingType, String buyerIdType, String buyerIdNumber) {
    public OrderDocumentInput(UUID orderId, String orderNumber, String creatorDisplayName,
            Instant createdAt, String customerName, String customerPhone,
            String buyerVatNumber, String buyerAddress, List<Line> lines,
            MoneyAmount totalBeforeDiscount, MoneyAmount discountAmount,
            MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossTotal) {
        this(orderId, orderNumber, creatorDisplayName, createdAt, customerName,
                customerPhone, buyerVatNumber, buyerAddress, lines, totalBeforeDiscount,
                discountAmount, netAmount, vatAmount, grossTotal, "CUSTOMER", null, null);
    }
    public record Line(int position, UUID catalogItemId, String categoryCode,
            String categoryNameAr, String kind, String nameAr, String unit,
            QuantityAmount quantity, String note, MoneyAmount catalogUnitGross,
            MoneyAmount appliedUnitGross, MoneyAmount grossBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount,
            MoneyAmount vatAmount, MoneyAmount grossAfterDiscount, int vatRatePercent) {
        public Line {
            Objects.requireNonNull(catalogItemId);
            Objects.requireNonNull(nameAr);
            Objects.requireNonNull(unit);
            Objects.requireNonNull(quantity);
            Objects.requireNonNull(catalogUnitGross);
            Objects.requireNonNull(appliedUnitGross);
            Objects.requireNonNull(grossBeforeDiscount);
            Objects.requireNonNull(discountAmount);
            Objects.requireNonNull(netAmount);
            Objects.requireNonNull(vatAmount);
            Objects.requireNonNull(grossAfterDiscount);
            if (position < 1 || vatRatePercent < 0 || vatRatePercent > 100
                    || grossAfterDiscount.value().compareTo(BigDecimal.ZERO) <= 0
                    || grossBeforeDiscount.value().subtract(discountAmount.value())
                            .compareTo(grossAfterDiscount.value()) != 0
                    || netAmount.value().add(vatAmount.value())
                            .compareTo(grossAfterDiscount.value()) != 0) {
                throw new IllegalArgumentException("Invalid saved document line");
            }
        }
    }

    public OrderDocumentInput {
        Objects.requireNonNull(orderId);
        if (orderNumber == null || !orderNumber.matches("[0-9]{8}")) {
            throw new IllegalArgumentException("Eight-digit order number required");
        }
        if (creatorDisplayName == null || creatorDisplayName.isBlank()) {
            throw new IllegalArgumentException("Order creator display name required");
        }
        Objects.requireNonNull(createdAt);
        lines = List.copyOf(Objects.requireNonNull(lines));
        if (lines.isEmpty() || lines.size() > 100) throw new IllegalArgumentException("Order lines required");
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).position() != index + 1) {
                throw new IllegalArgumentException("Order line positions must be consecutive");
            }
        }
        if (totalBeforeDiscount == null || discountAmount == null || netAmount == null
                || vatAmount == null || grossTotal == null
                || sum(lines, Line::grossBeforeDiscount).compareTo(totalBeforeDiscount.value()) != 0
                || sum(lines, Line::discountAmount).compareTo(discountAmount.value()) != 0
                || sum(lines, Line::netAmount).compareTo(netAmount.value()) != 0
                || sum(lines, Line::vatAmount).compareTo(vatAmount.value()) != 0
                || sum(lines, Line::grossAfterDiscount).compareTo(grossTotal.value()) != 0
                || netAmount.value().add(vatAmount.value()).compareTo(grossTotal.value()) != 0) {
            throw new IllegalArgumentException("Saved document totals do not reconcile");
        }
    }

    private static BigDecimal sum(List<Line> lines,
            java.util.function.Function<Line, MoneyAmount> field) {
        return lines.stream().map(line -> field.apply(line).value())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
