package com.rowad.tasks;

import com.rowad.operations.BusinessRuleException;

/** Payment state required when binding a new production task to an order. */
final class TaskOrderPaymentPolicy {
    private TaskOrderPaymentPolicy() {}

    static void requireEligible(String status) {
        if ("PAID".equals(status) || "PARTIALLY_PAID".equals(status)) return;
        if ("REFUNDED".equals(status)) throw BusinessRuleException.conflict(
                "TASK_ORDER_REFUNDED", "لا يمكن إنشاء مهمة لطلب مسترد.");
        throw BusinessRuleException.conflict("TASK_ORDER_PAYMENT_REQUIRED",
                "يمكن إنشاء مهمة فقط لطلب مسدد جزئياً أو بالكامل.");
    }
}
