package com.rowad.payments;

import com.rowad.shared.validation.CodePointLength;

/** The only caller-supplied refund value; all financial values come from the payment. */
public record RefundRequest(
        @CodePointLength(max = 1000, message = "ملاحظة الاسترداد طويلة جداً أو تحتوي محارف غير آمنة.")
        String note) {}
