package com.rowad.orders.pricing;

/** Pure domain validation failure; the future API adapter maps it to Arabic 422. */
public final class PricingException extends RuntimeException {
    private final String code;

    public PricingException(String code, String arabicMessage) {
        super(arabicMessage);
        this.code = code;
    }

    public String code() { return code; }
}
