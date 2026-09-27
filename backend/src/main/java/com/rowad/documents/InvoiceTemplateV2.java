package com.rowad.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** Retained A4 invoice layout. The complete result is stored in each issued snapshot. */
final class InvoiceTemplateV2 {
    static final String VERSION = "invoice-v2";
    static final String LEGAL_FOOTER = "نسخة داخلية لإدارة الطلبات، ولا تغني عن الفاتورة الضريبية الصادرة من النظام المعتمد.";
    static final String TAX_FOOTER = "نسخة داخلية غير مرتبطة بمنصة فاتورة. لا تثبت اعتماداً أو تخليصاً من هيئة الزكاة والضريبة والجمارك.";
    private static final String CSS = resource("print.css");
    private static final String LOW_INK_CSS = resource("low-ink.css");

    private InvoiceTemplateV2() {}

    static String render(CompanySnapshotInput company, OrderDocumentInput order,
            LogoSnapshotInput logo, String number, Instant issuedAt, String issuer) {
        return renderAs(company, order, logo, number, issuedAt, issuer,
                "فاتورة", "الفاتورة", LEGAL_FOOTER, "");
    }

    static String renderQuotation(CompanySnapshotInput company, OrderDocumentInput order,
            LogoSnapshotInput logo) {
        return renderAs(company, order, logo, "Q-" + order.orderNumber(),
                order.createdAt(), order.creatorDisplayName(), "عرض سعر", "عرض السعر",
                "عرض سعر غير ضريبي. لا يمثل فاتورة أو إثبات سداد.", "");
    }

    static String renderTaxInvoice(ReceiptSnapshotFactory.Input input) {
        String title = taxTitle(input.order());
        var code = TaxInvoicePreviewQr.create(input);
        String qr = "<div class=\"invoice-qr\"><img alt=\"رمز نص بيانات الفاتورة\" src=\""
                + code.image() + "\"><span>" + (code.complete()
                    ? "امسح لقراءة بيانات الفاتورة كاملة" : "امسح لقراءة ملخص الفاتورة")
                + "</span></div>";
        return renderAs(input.company(), input.order(), input.logo(),
                "TI-" + input.order().orderNumber(), input.paidAt(),
                input.cashierDisplayName(), title, "الفاتورة الضريبية",
                TAX_FOOTER,
                qr);
    }

    static String taxTitle(OrderDocumentInput order) {
        return "COMPANY".equals(order.billingType()) ? "فاتورة ضريبية" : "فاتورة ضريبية مبسطة";
    }

    private static String renderAs(CompanySnapshotInput company, OrderDocumentInput order,
            LogoSnapshotInput logo, String number, Instant issuedAt, String issuer,
            String title, String definiteTitle, String footer, String extraMarkup) {
        StringBuilder html = new StringBuilder(DocumentTemplateV1.open(title, CSS));
        html.append("<main><header class=\"masthead\"><div class=\"company\"><h1>")
                .append(title).append("</h1><p class=\"company-name\">")
                .append(DocumentTemplateV1.escape(company.legalName()))
                .append("</p><p>السجل التجاري: ")
                .append(DocumentTemplateV1.ltr(company.commercialRegistration()))
                .append(" <span class=\"separator\">|</span> الرقم الضريبي: ")
                .append(DocumentTemplateV1.ltr(company.vatRegistration()))
                .append("</p><p>").append(DocumentTemplateV1.escape(company.address()))
                .append("</p></div><div class=\"brand\">")
                .append(DocumentTemplateV1.logo(logo))
                .append("</div></header>");
        html.append("<section class=\"meta\" aria-label=\"بيانات ").append(definiteTitle)
                .append(" والعميل\">")
                .append("<div><b>رقم ").append(definiteTitle).append("</b><span>")
                .append(DocumentTemplateV1.ltr(number)).append("</span></div>")
                .append("<div><b>رقم الطلب</b><span>")
                .append(DocumentTemplateV1.ltr(order.orderNumber())).append("</span></div>")
                .append("<div><b>تاريخ الإصدار</b><span>")
                .append(DocumentTemplateV1.date(issuedAt)).append("</span></div>")
                .append("<div><b>أصدرها</b><span>")
                .append(DocumentTemplateV1.escape(issuer)).append("</span></div>")
                .append("</section><section class=\"buyer\" aria-label=\"بيانات العميل\"><h2>بيانات العميل</h2>")
                .append("<div class=\"buyer-grid\"><div><b>نوع المشتري</b><span>")
                .append("COMPANY".equals(order.billingType()) ? "شركة" : "عميل")
                .append("</span></div></div>")
                .append("<div class=\"buyer-grid\">");
        if (order.customerName() != null) html.append("<div><b>الاسم</b><span>")
                .append(DocumentTemplateV1.escape(order.customerName())).append("</span></div>");
        if (order.customerPhone() != null) html.append("<div><b>الجوال</b><span>")
                .append(DocumentTemplateV1.ltr(order.customerPhone())).append("</span></div>");
        if (order.buyerVatNumber() != null) html.append("<div><b>الرقم الضريبي</b><span>")
                .append(DocumentTemplateV1.ltr(order.buyerVatNumber())).append("</span></div>");
        if (order.buyerAddress() != null) html.append("<div><b>العنوان</b><span>")
                .append(DocumentTemplateV1.escape(order.buyerAddress())).append("</span></div>");
        if (order.buyerIdType() != null && order.buyerIdNumber() != null) {
            html.append("<div><b>تعريف المشتري (")
                    .append(DocumentTemplateV1.escape(order.buyerIdType()))
                    .append(")</b><span>")
                    .append(DocumentTemplateV1.ltr(order.buyerIdNumber()))
                    .append("</span></div>");
        }
        html.append("</div></section>");
        html.append("<section class=\"items\" aria-label=\"بنود ").append(definiteTitle)
                .append("\"><h2>البنود</h2><table><thead>")
                .append("<tr class=\"repeat-identity\"><th colspan=\"7\">")
                .append(title).append(" ")
                .append(DocumentTemplateV1.ltr(number)).append(" <span>|</span> طلب ")
                .append(DocumentTemplateV1.ltr(order.orderNumber())).append(" <span>|</span> ")
                .append(DocumentTemplateV1.escape(company.legalName()))
                .append("</th></tr><tr class=\"columns\"><th>الصنف والوصف</th><th>الكمية</th>")
                .append("<th>سعر الوحدة</th><th>الخصم</th><th>الوعاء الضريبي</th>")
                .append("<th>ضريبة القيمة المضافة</th><th>الإجمالي</th></tr></thead><tbody>");
        for (var line : order.lines()) {
            html.append("<tr><td class=\"item-name\">")
                    .append(DocumentTemplateV1.escape(line.nameAr()));
            if (line.note() != null && !line.note().isBlank()) html.append("<small>")
                    .append(DocumentTemplateV1.escape(line.note())).append("</small>");
            html.append("</td><td>").append(DocumentTemplateV1.ltr(line.quantity().asJson()))
                    .append("<small>").append(DocumentTemplateV1.escape(line.unit()))
                    .append("</small></td><td>")
                    .append(DocumentTemplateV1.money(line.appliedUnitGross().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.discountAmount().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.netAmount().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.vatAmount().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.grossAfterDiscount().asJson()))
                    .append("</td></tr>");
        }
        html.append("</tbody></table></section><section class=\"final-summary")
                .append(extraMarkup.isBlank() ? "" : " with-qr")
                .append("\">"
                + "<div class=\"summary-identity\">").append(title).append(" ")
                .append(DocumentTemplateV1.ltr(number)).append(" <span>|</span> طلب ")
                .append(DocumentTemplateV1.ltr(order.orderNumber()))
                .append("</div><div class=\"totals\" aria-label=\"إجماليات ")
                .append(definiteTitle).append("\">")
                .append("<div><span>قبل الخصم</span><b>")
                .append(DocumentTemplateV1.money(order.totalBeforeDiscount().asJson()))
                .append("</b></div><div><span>الخصم</span><b>")
                .append(DocumentTemplateV1.money(order.discountAmount().asJson()))
                .append("</b></div><div><span>الوعاء الضريبي</span><b>")
                .append(DocumentTemplateV1.money(order.netAmount().asJson()))
                .append("</b></div><div><span>ضريبة القيمة المضافة</span><b>")
                .append(DocumentTemplateV1.money(order.vatAmount().asJson()))
                .append("</b></div><div class=\"grand\"><span>الإجمالي</span><b>")
                .append(DocumentTemplateV1.money(order.grossTotal().asJson()))
                .append("</b></div></div>").append(extraMarkup).append("<footer>")
                .append(footer).append("</footer></section></main>")
                .append(DocumentTemplateV1.close());
        return html.toString();
    }

    // A print-only stylesheet is retained but deliberately not activated without an
    // owner-approved monochrome logo. Recoloring an approved color logo is not approval.
    static String lowInkCss() { return LOW_INK_CSS; }

    private static String resource(String name) {
        try (var stream = InvoiceTemplateV2.class.getResourceAsStream(
                "/documents/invoice/v2/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing invoice-v2 asset: " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Invoice-v2 asset read failed", failure);
        }
    }
}
