package com.rowad.documents;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Canonical issue-time payload and escaped HTML fragments shared by both documents. */
final class DocumentSnapshotContent {
    private DocumentSnapshotContent() {}

    static Map<String, Object> order(OrderDocumentInput order) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("id", order.orderId().toString());
        value.put("number", order.orderNumber());
        value.put("creatorDisplayName", order.creatorDisplayName());
        value.put("createdAt", order.createdAt().toString());
        value.put("buyer", buyer(order));
        List<Map<String, Object>> lines = new ArrayList<>();
        for (var line : order.lines()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("position", line.position());
            row.put("catalogItemId", line.catalogItemId().toString());
            row.put("categoryCode", line.categoryCode());
            row.put("categoryNameAr", line.categoryNameAr());
            row.put("kind", line.kind());
            row.put("nameAr", line.nameAr());
            row.put("unit", line.unit());
            row.put("quantity", line.quantity().asJson());
            row.put("note", line.note());
            row.put("catalogUnitGross", line.catalogUnitGross().asJson());
            row.put("appliedUnitGross", line.appliedUnitGross().asJson());
            row.put("grossBeforeDiscount", line.grossBeforeDiscount().asJson());
            row.put("discountAmount", line.discountAmount().asJson());
            row.put("netAmount", line.netAmount().asJson());
            row.put("vatAmount", line.vatAmount().asJson());
            row.put("grossAfterDiscount", line.grossAfterDiscount().asJson());
            row.put("vatRatePercent", line.vatRatePercent());
            lines.add(row);
        }
        value.put("lines", lines);
        value.put("totals", totals(order));
        return value;
    }

    static Map<String, Object> buyer(OrderDocumentInput order) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("name", order.customerName());
        value.put("phone", order.customerPhone());
        value.put("vatNumber", order.buyerVatNumber());
        value.put("address", order.buyerAddress());
        value.put("billingType", order.billingType());
        value.put("idType", order.buyerIdType());
        value.put("idNumber", order.buyerIdNumber());
        return value;
    }

    private static Map<String, Object> totals(OrderDocumentInput order) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("beforeDiscount", order.totalBeforeDiscount().asJson());
        value.put("discount", order.discountAmount().asJson());
        value.put("net", order.netAmount().asJson());
        value.put("vat", order.vatAmount().asJson());
        value.put("gross", order.grossTotal().asJson());
        return value;
    }

    static Map<String, Object> assets(CompanySnapshotInput company,
            LogoSnapshotInput logo, String templateVersion) {
        UUID selected = company.logoAssetId();
        Integer selectedVersion = company.logoVersion();
        if ((selected == null) != (selectedVersion == null)
                || selected != null && (logo == null || !selected.equals(logo.id())
                        || !selectedVersion.equals(logo.version()))
                || selected == null && logo != null) {
            throw new IllegalArgumentException("Issue-time logo must match company selection");
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("templateVersion", templateVersion);
        value.put("fontVersion", DocumentTemplateV1.FONT_VERSION);
        value.put("fontRegularSha256", DocumentTemplateV1.fontRegularSha256());
        value.put("fontBoldSha256", DocumentTemplateV1.fontBoldSha256());
        value.put("logoAssetId", logo == null ? null : logo.id().toString());
        value.put("logoVersion", logo == null ? null : logo.version());
        value.put("logoSha256", logo == null ? null : logo.checksumSha256());
        return value;
    }

    static String htmlHeader(String title, String number, CompanySnapshotInput company,
            LogoSnapshotInput logo, OrderDocumentInput order, java.time.Instant issuedAt,
            String actorLabel, String actorName) {
        StringBuilder html = new StringBuilder(DocumentTemplateV1.open(title));
        html.append("<header><div><h1>").append(DocumentTemplateV1.escape(title))
                .append("</h1><p>").append(DocumentTemplateV1.escape(company.legalName()))
                .append("</p><p>السجل التجاري: ")
                .append(DocumentTemplateV1.ltr(company.commercialRegistration()))
                .append(" | الرقم الضريبي: ")
                .append(DocumentTemplateV1.ltr(company.vatRegistration()))
                .append("</p><p>").append(DocumentTemplateV1.escape(company.address()))
                .append("</p></div>").append(DocumentTemplateV1.logo(logo)).append("</header>");
        html.append("<h2>بيانات المستند</h2><div class=\"identity\">"
                + "<div><span class=\"label\">رقم المستند:</span> ")
                .append(DocumentTemplateV1.ltr(number))
                .append("</div><div><span class=\"label\">رقم الطلب:</span> ")
                .append(DocumentTemplateV1.ltr(order.orderNumber()))
                .append("</div><div><span class=\"label\">التاريخ:</span> ")
                .append(DocumentTemplateV1.date(issuedAt))
                .append("</div><div><span class=\"label\">")
                .append(DocumentTemplateV1.escape(actorLabel)).append(":</span> ")
                .append(DocumentTemplateV1.escape(actorName)).append("</div></div>");
        html.append("<h2>بيانات العميل</h2><div class=\"parties\">");
        if (order.customerName() != null) html.append("<div><span class=\"label\">الاسم:</span> ")
                .append(DocumentTemplateV1.escape(order.customerName())).append("</div>");
        if (order.customerPhone() != null) html.append("<div><span class=\"label\">الجوال:</span> ")
                .append(DocumentTemplateV1.ltr(order.customerPhone())).append("</div>");
        if (order.buyerVatNumber() != null) html.append("<div><span class=\"label\">الرقم الضريبي:</span> ")
                .append(DocumentTemplateV1.ltr(order.buyerVatNumber())).append("</div>");
        if (order.buyerAddress() != null) html.append("<div><span class=\"label\">العنوان:</span> ")
                .append(DocumentTemplateV1.escape(order.buyerAddress())).append("</div>");
        html.append("</div>");
        return html.toString();
    }

    static String htmlLinesAndTotals(OrderDocumentInput order) {
        StringBuilder html = new StringBuilder("<h2>البنود</h2><table><thead><tr>"
                + "<th>الصنف</th><th>الكمية</th><th>سعر الوحدة</th><th>الخصم</th>"
                + "<th>الصافي</th><th>الضريبة</th><th>الإجمالي</th></tr></thead><tbody>");
        for (var line : order.lines()) {
            html.append("<tr><td>").append(DocumentTemplateV1.escape(line.nameAr()));
            if (line.note() != null) html.append("<br><small>")
                    .append(DocumentTemplateV1.escape(line.note())).append("</small>");
            html.append("</td><td>").append(DocumentTemplateV1.ltr(line.quantity().asJson()))
                    .append(" ").append(DocumentTemplateV1.escape(line.unit()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.appliedUnitGross().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.discountAmount().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.netAmount().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.vatAmount().asJson()))
                    .append("</td><td>").append(DocumentTemplateV1.money(line.grossAfterDiscount().asJson()))
                    .append("</td></tr>");
        }
        html.append("</tbody></table><div class=\"totals\">"
                + "<div>قبل الخصم: ").append(DocumentTemplateV1.money(order.totalBeforeDiscount().asJson()))
                .append("</div><div>الخصم: ").append(DocumentTemplateV1.money(order.discountAmount().asJson()))
                .append("</div><div>الصافي: ").append(DocumentTemplateV1.money(order.netAmount().asJson()))
                .append("</div><div>ضريبة القيمة المضافة: ")
                .append(DocumentTemplateV1.money(order.vatAmount().asJson()))
                .append("</div><div class=\"amount\">الإجمالي: ")
                .append(DocumentTemplateV1.money(order.grossTotal().asJson()))
                .append("</div></div>");
        return html.toString();
    }
}
