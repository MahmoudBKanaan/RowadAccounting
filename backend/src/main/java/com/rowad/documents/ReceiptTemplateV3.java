package com.rowad.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A receipt acknowledges a full manually confirmed payment, not a gateway transaction. */
final class ReceiptTemplateV3 {
    static final String VERSION = "receipt-v3";
    static final String STATEMENT = "تم تسجيل تأكيد السداد في النظام.";
    private static final String CSS = resource("print.css");

    private ReceiptTemplateV3() {}

    static String render(ReceiptSnapshotFactory.Input input) {
        var company = input.company();
        var order = input.order();
        StringBuilder html = new StringBuilder(DocumentTemplateV1.open("إيصال", CSS));
        html.append("<main><header class=\"masthead\"><div class=\"company\"><h1>إيصال</h1>")
                .append("<p class=\"company-name\">")
                .append(DocumentTemplateV1.escape(company.legalName()))
                .append("</p><p>السجل التجاري: ")
                .append(DocumentTemplateV1.ltr(company.commercialRegistration()))
                .append(" <span class=\"separator\">|</span> الرقم الضريبي: ")
                .append(DocumentTemplateV1.ltr(company.vatRegistration()))
                .append("</p><p>").append(DocumentTemplateV1.escape(company.address()))
                .append("</p></div><div class=\"brand\">")
                .append(DocumentTemplateV1.logo(input.logo()))
                .append("</div></header>");
        html.append("<section class=\"document-meta\" aria-label=\"بيانات الإيصال\">"
                + "<h2>بيانات الإيصال</h2><dl>")
                .append(fact("رقم الإيصال", DocumentTemplateV1.ltr(input.receiptNumber())))
                .append(fact("رقم الطلب", DocumentTemplateV1.ltr(order.orderNumber())))
                .append(fact("وقت تأكيد السداد", DocumentTemplateV1.date(input.paidAt())))
                .append(fact("أكد السداد", DocumentTemplateV1.escape(input.cashierDisplayName())));
        if (input.invoiceNumberAtPayment() != null) {
            html.append(fact("الفاتورة عند السداد",
                    DocumentTemplateV1.ltr(input.invoiceNumberAtPayment())));
        }
        html.append("</dl></section>");
        if (present(order.customerName()) || present(order.customerPhone())
                || present(order.buyerVatNumber()) || present(order.buyerAddress())) {
            html.append("<section class=\"buyer\" aria-label=\"بيانات العميل\"><h2>بيانات العميل</h2><dl>");
            if (present(order.customerName())) html.append(fact("الاسم",
                    DocumentTemplateV1.escape(order.customerName())));
            if (present(order.customerPhone())) html.append(fact("الجوال",
                    DocumentTemplateV1.ltr(order.customerPhone())));
            if (present(order.buyerVatNumber())) html.append(fact("الرقم الضريبي",
                    DocumentTemplateV1.ltr(order.buyerVatNumber())));
            if (present(order.buyerAddress())) html.append(fact("العنوان",
                    DocumentTemplateV1.escape(order.buyerAddress())));
            html.append("</dl></section>");
        }
        html.append("<section class=\"payment\" aria-label=\"المبلغ المؤكد كاملاً\">"
                + "<h2>المبلغ المؤكد كاملاً</h2><dl>")
                .append(fact("الوعاء الضريبي", DocumentTemplateV1.money(input.paidNet().asJson())))
                .append(fact("ضريبة القيمة المضافة", DocumentTemplateV1.money(input.paidVat().asJson())))
                .append("<div class=\"grand\">")
                .append(fact("الإجمالي المؤكد", DocumentTemplateV1.money(input.paidGross().asJson())))
                .append("</div></dl></section><p class=\"acknowledgement\">")
                .append(STATEMENT)
                .append("</p><footer>هذا الإيصال يوثق تأكيداً يدوياً ولا يمثل معالجة دفع إلكترونية. "
                        + "لا يغيّر طبع الإيصال حالة الطلب أو مبلغ السداد.</footer></main>")
                .append(DocumentTemplateV1.close());
        return html.toString();
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }

    private static String fact(String label, String value) {
        return "<div><dt>" + DocumentTemplateV1.escape(label) + "</dt><dd>" + value
                + "</dd></div>";
    }

    private static String resource(String name) {
        // The print stylesheet is unchanged; reuse its retained v2 bytes.
        try (var stream = ReceiptTemplateV3.class.getResourceAsStream(
                "/documents/receipt/v2/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing receipt-v3 asset: " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Receipt-v3 asset read failed", failure);
        }
    }
}
