package com.rowad.documents;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Complete readable view of the values printed on a payment-time tax invoice. */
final class TaxInvoiceText {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm")
            .withZone(ZoneId.of("Asia/Riyadh"));

    private TaxInvoiceText() {}

    static String render(ReceiptSnapshotFactory.Input input, String paymentStatus) {
        var company = input.company();
        var order = input.order();
        var text = new StringBuilder();
        text.append(InvoiceTemplateV2.taxTitle(order)).append('\n');
        append(text, "اسم البائع", company.legalName());
        append(text, "السجل التجاري", company.commercialRegistration());
        append(text, "الرقم الضريبي للبائع", company.vatRegistration());
        append(text, "عنوان البائع", company.address());
        append(text, "رقم الفاتورة", "TI-" + order.orderNumber());
        append(text, "رقم الطلب", order.orderNumber());
        append(text, "تاريخ الإصدار", DATE.format(input.paidAt()));
        append(text, "أصدرها", input.cashierDisplayName());
        append(text, "نوع المشتري", "COMPANY".equals(order.billingType()) ? "شركة" : "عميل");
        append(text, "اسم المشتري", order.customerName());
        append(text, "جوال المشتري", order.customerPhone());
        append(text, "الرقم الضريبي للمشتري", order.buyerVatNumber());
        append(text, "عنوان المشتري", order.buyerAddress());
        if (order.buyerIdType() != null && order.buyerIdNumber() != null) {
            append(text, "تعريف المشتري (" + order.buyerIdType() + ")", order.buyerIdNumber());
        }
        text.append("البنود:\n");
        for (var item : order.lines()) {
            text.append(item.position()).append(". ").append(item.nameAr()).append('\n');
            append(text, "  الوصف", item.note());
            append(text, "  الكمية", item.quantity().asJson() + " " + item.unit());
            append(text, "  سعر الوحدة", money(item.appliedUnitGross().asJson()));
            append(text, "  الخصم", money(item.discountAmount().asJson()));
            append(text, "  الوعاء الضريبي", money(item.netAmount().asJson()));
            append(text, "  ضريبة القيمة المضافة", money(item.vatAmount().asJson()));
            append(text, "  الإجمالي", money(item.grossAfterDiscount().asJson()));
        }
        append(text, "قبل الخصم", money(order.totalBeforeDiscount().asJson()));
        append(text, "الخصم", money(order.discountAmount().asJson()));
        append(text, "الوعاء الضريبي", money(order.netAmount().asJson()));
        append(text, "ضريبة القيمة المضافة", money(order.vatAmount().asJson()));
        append(text, "الإجمالي", money(order.grossTotal().asJson()));
        if (paymentStatus != null) text.append(CurrentPaymentStatusPdf.label(paymentStatus)).append('\n');
        text.append(InvoiceTemplateV2.TAX_FOOTER).append('\n');
        return text.toString();
    }

    static String summary(ReceiptSnapshotFactory.Input input, boolean includeLines) {
        var company = input.company();
        var order = input.order();
        var text = new StringBuilder("ملخص نصي للفاتورة؛ التفاصيل الكاملة في المستند المطبوع\n");
        text.append(InvoiceTemplateV2.taxTitle(order)).append('\n');
        append(text, "رقم الفاتورة", "TI-" + order.orderNumber());
        append(text, "رقم الطلب", order.orderNumber());
        append(text, "التاريخ", DATE.format(input.paidAt()));
        append(text, "البائع", company.legalName());
        append(text, "الرقم الضريبي للبائع", company.vatRegistration());
        append(text, "المشتري", order.customerName());
        append(text, "جوال المشتري", order.customerPhone());
        append(text, "الرقم الضريبي للمشتري", order.buyerVatNumber());
        append(text, "عدد البنود", String.valueOf(order.lines().size()));
        if (includeLines) {
            for (var item : order.lines()) {
                text.append(item.position()).append(". ").append(item.nameAr())
                        .append(" × ").append(item.quantity().asJson()).append(' ')
                        .append(item.unit()).append(" = ")
                        .append(money(item.grossAfterDiscount().asJson())).append('\n');
            }
        }
        append(text, "الإجمالي", money(order.grossTotal().asJson()));
        append(text, "ضريبة القيمة المضافة", money(order.vatAmount().asJson()));
        return text.toString();
    }

    static String compactSummary(ReceiptSnapshotFactory.Input input, int shownLines) {
        var order = input.order();
        var text = new StringBuilder("ملخص الفاتورة؛ التفاصيل الكاملة في المستند المطبوع\n");
        append(text, "رقم الفاتورة", "TI-" + order.orderNumber());
        append(text, "التاريخ", DATE.format(input.paidAt()));
        append(text, "البائع", input.company().legalName());
        append(text, "الرقم الضريبي للبائع", input.company().vatRegistration());
        append(text, "المشتري", order.customerName());
        append(text, "الجوال", order.customerPhone());
        append(text, "عدد البنود", String.valueOf(order.lines().size()));
        for (int index = 0; index < Math.min(shownLines, order.lines().size()); index++) {
            var item = order.lines().get(index);
            text.append(item.position()).append(". ").append(item.nameAr()).append("؛ ")
                    .append(item.quantity().asJson()).append(' ').append(item.unit())
                    .append("؛ ").append(money(item.grossAfterDiscount().asJson()))
                    .append('\n');
        }
        if (shownLines < order.lines().size()) text.append("بقية البنود في الفاتورة المطبوعة\n");
        append(text, "الضريبة", money(order.vatAmount().asJson()));
        append(text, "الإجمالي", money(order.grossTotal().asJson()));
        return text.toString();
    }

    static String minimum(ReceiptSnapshotFactory.Input input) {
        var text = new StringBuilder("ملخص الفاتورة\n");
        append(text, "رقم الفاتورة", "TI-" + input.order().orderNumber());
        append(text, "البائع", limit(input.company().legalName(), 60));
        append(text, "الرقم الضريبي", input.company().vatRegistration());
        append(text, "التاريخ", DATE.format(input.paidAt()));
        append(text, "الإجمالي", money(input.paidGross().asJson()));
        append(text, "الضريبة", money(input.paidVat().asJson()));
        return text.toString();
    }

    static String essentialSummary(ReceiptSnapshotFactory.Input input) {
        var text = new StringBuilder("ملخص الفاتورة\n");
        append(text, "رقم الفاتورة", "TI-" + input.order().orderNumber());
        append(text, "البائع", limit(input.company().legalName(), 50));
        append(text, "الرقم الضريبي", input.company().vatRegistration());
        append(text, "التاريخ", DATE.format(input.paidAt()));
        append(text, "المشتري", limit(input.order().customerName(), 50));
        append(text, "الجوال", input.order().customerPhone());
        append(text, "عدد البنود", String.valueOf(input.order().lines().size()));
        append(text, "الإجمالي", money(input.paidGross().asJson()));
        append(text, "الضريبة", money(input.paidVat().asJson()));
        return text.toString();
    }

    private static String limit(String value, int maxCodePoints) {
        if (value == null || value.codePointCount(0, value.length()) <= maxCodePoints) return value;
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints)) + "…";
    }

    private static void append(StringBuilder text, String label, String value) {
        if (value != null && !value.isBlank()) text.append(label).append(": ").append(value).append('\n');
    }

    private static String money(String value) { return value + " ر.س"; }
}
