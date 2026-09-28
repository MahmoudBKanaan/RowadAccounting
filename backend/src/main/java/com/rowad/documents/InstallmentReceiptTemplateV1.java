package com.rowad.documents;

import com.rowad.shared.api.MoneyAmount;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Receipt for a collected installment; never presented as a tax invoice. */
final class InstallmentReceiptTemplateV1 {
    private static final String CSS = css();

    private InstallmentReceiptTemplateV1() {}

    static String render(ReceiptSnapshotFactory.Input input, MoneyAmount totalPaid) {
        var order = input.order();
        var company = input.company();
        var remaining = new MoneyAmount(order.grossTotal().value().subtract(totalPaid.value()));
        StringBuilder html = new StringBuilder(DocumentTemplateV1.open("إيصال دفعة جزئية", CSS));
        html.append("<main><header class=\"masthead\"><div class=\"company\"><h1>إيصال دفعة جزئية</h1>")
                .append("<p class=\"company-name\">")
                .append(DocumentTemplateV1.escape(company.legalName()))
                .append("</p><p>السجل التجاري: ")
                .append(DocumentTemplateV1.ltr(company.commercialRegistration()))
                .append(" <span class=\"separator\">|</span> الرقم الضريبي: ")
                .append(DocumentTemplateV1.ltr(company.vatRegistration()))
                .append("</p><p>").append(DocumentTemplateV1.escape(company.address()))
                .append("</p></div><div class=\"brand\">")
                .append(DocumentTemplateV1.logo(input.logo()))
                .append("</div></header><section class=\"document-meta\"><h2>بيانات الإيصال</h2><dl>")
                .append(fact("رقم الإيصال", DocumentTemplateV1.ltr(input.receiptNumber())))
                .append(fact("رقم الطلب", DocumentTemplateV1.ltr(order.orderNumber())))
                .append(fact("وقت استلام الدفعة", DocumentTemplateV1.date(input.paidAt())))
                .append(fact("سجلها", DocumentTemplateV1.escape(input.cashierDisplayName())))
                .append("</dl></section><section class=\"buyer\"><h2>العميل</h2><dl>");
        if (order.customerName() != null) html.append(fact("الاسم",
                DocumentTemplateV1.escape(order.customerName())));
        if (order.customerPhone() != null) html.append(fact("الجوال",
                DocumentTemplateV1.ltr(order.customerPhone())));
        html.append("</dl></section><section class=\"payment\"><h2>حساب السداد</h2><dl>")
                .append(fact("إجمالي الطلب الكامل", DocumentTemplateV1.money(order.grossTotal().asJson())))
                .append(fact("المبلغ المستلم لهذه الدفعة", DocumentTemplateV1.money(input.paidGross().asJson())))
                .append(fact("إجمالي المبلغ المستلم", DocumentTemplateV1.money(totalPaid.asJson())))
                .append("<div class=\"grand\">")
                .append(fact("المتبقي من الطلب", DocumentTemplateV1.money(remaining.asJson())))
                .append("</div></dl></section><p class=\"acknowledgement\">تم تسجيل هذه الدفعة الجزئية في النظام.</p>")
                .append("<footer>هذا إيصال لدفعة جزئية، وليس فاتورة ضريبية أو إثبات معالجة دفع إلكترونية. "
                        + "تصدر نسخة الفاتورة الكاملة بعد سداد الرصيد المتبقي.</footer></main>")
                .append(DocumentTemplateV1.close());
        return html.toString();
    }

    private static String fact(String label, String value) {
        return "<div><dt>" + DocumentTemplateV1.escape(label) + "</dt><dd>" + value
                + "</dd></div>";
    }

    private static String css() {
        try (var stream = InstallmentReceiptTemplateV1.class.getResourceAsStream(
                "/documents/receipt/v2/print.css")) {
            if (stream == null) throw new IllegalStateException("Missing receipt stylesheet");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Unable to read receipt stylesheet", failure);
        }
    }
}
