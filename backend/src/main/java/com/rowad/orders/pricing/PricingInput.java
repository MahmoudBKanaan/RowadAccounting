package com.rowad.orders.pricing;

import com.rowad.orders.PricingMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Catalog values are resolved and verified by the caller before pure pricing. */
public record PricingInput(PricingMode mode, int discountPercent, List<Line> lines) {
    public PricingInput {
        if (lines != null) lines = Collections.unmodifiableList(new ArrayList<>(lines));
    }

    /** manualUnitGross is present only in MANUAL mode; order positions follow list order. */
    public record Line(UUID catalogItemId, BigDecimal catalogUnitGross,
            BigDecimal manualUnitGross, BigDecimal quantity) {}
}
