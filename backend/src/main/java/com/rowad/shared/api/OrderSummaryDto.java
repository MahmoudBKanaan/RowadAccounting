package com.rowad.shared.api;

import com.rowad.orders.OrderNumber;
import java.util.UUID;

/** Contract projection only; authorization and business reads are not released. */
public record OrderSummaryDto(UUID id, OrderNumber number, String status,
        MoneyAmount grossTotal, UtcTimestamp createdAt) {
}
