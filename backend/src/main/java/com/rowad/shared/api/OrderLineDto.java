package com.rowad.shared.api;

import java.util.UUID;

public record OrderLineDto(UUID catalogItemId, String name, QuantityAmount quantity,
        MoneyAmount unitPriceGross, MoneyAmount grossAfterDiscount) {
}
