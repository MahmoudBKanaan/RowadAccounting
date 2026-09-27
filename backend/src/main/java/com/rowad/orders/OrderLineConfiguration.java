package com.rowad.orders;

import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.util.List;
import java.util.UUID;

/** Optional configured-line inputs; all prices and quantities are verified server-side. */
public record OrderLineConfiguration(Integer itemCount, QuantityAmount lengthCm,
        QuantityAmount widthCm, List<UUID> selectedOptionIds, Integer discountPercent,
        MoneyAmount manualUnitGross) {
    public OrderLineConfiguration {
        selectedOptionIds = selectedOptionIds == null ? List.of() : List.copyOf(selectedOptionIds);
    }
}
