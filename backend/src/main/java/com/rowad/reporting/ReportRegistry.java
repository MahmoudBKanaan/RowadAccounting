package com.rowad.reporting;

import com.rowad.operations.BusinessRuleException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Fixed report vocabulary from KB §13 and ROWAD.docx Appendix E. No client value is a SQL identifier. */
@Component
public final class ReportRegistry {
    public record Field(String key, String label) {}
    public record Definition(String key, String label, List<Field> columns,
            List<Field> summaries, Map<String, String> filters, Map<String, String> dateBases) {
        public Definition {
            columns = List.copyOf(columns);
            summaries = List.copyOf(summaries);
            filters = Map.copyOf(filters);
            dateBases = Map.copyOf(dateBases);
        }
    }

    private static Field f(String key, String label) { return new Field(key, label); }
    private static Map<String, String> m(String... pairs) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put(pairs[i], pairs[i + 1]);
        return result;
    }

    private static final List<Definition> DEFINITIONS = List.of(
        new Definition("order-register", "سجل الطلبات",
            List.of(f("number", "رقم الطلب"), f("creator", "المنشئ"), f("customer", "العميل"),
                f("status", "الحالة"), f("issued", "إصدار الفاتورة"), f("gross", "الإجمالي"),
                f("paidTotal", "السداد المسجل"), f("remainingBalance", "المتبقي"),
                f("net", "الصافي"), f("vat", "ضريبة القيمة المضافة"), f("discount", "الخصم"),
                f("createdAt", "تاريخ الإنشاء"), f("issuedAt", "تاريخ الإصدار")),
            List.of(f("orderCount", "عدد الطلبات"), f("gross", "مجموع الإجمالي"),
                f("paidTotal", "مجموع السداد المسجل"),
                f("remainingBalance", "مجموع المتبقي"),
                f("net", "مجموع الصافي"), f("vat", "مجموع الضريبة"), f("discount", "مجموع الخصم")),
            m("status", "حالة الطلب", "creatorId", "المنشئ", "customer", "العميل",
                "customerPhone", "الجوال", "number", "رقم الطلب", "itemId", "الصنف",
                "issueState", "حالة الإصدار"), m("creation", "تاريخ إنشاء الطلب")),
        new Definition("current-financial-position", "المركز المالي الحالي",
            List.of(f("status", "الحالة الحالية"), f("orderCount", "عدد الطلبات"),
                f("gross", "قيمة الطلبات"), f("currentlyPaid", "المدفوع حالياً"),
                f("pendingBalance", "المتبقي المعلق")),
            List.of(f("pendingBalance", "الرصيد المعلق"), f("currentlyPaid", "المدفوع حالياً"),
                f("recordedRefunds", "الاستردادات المسجلة"),
                f("nonRefundedOrderValue", "قيمة الطلبات غير المستردة")),
            m("creatorId", "المنشئ", "itemId", "الصنف"), m("creation", "تاريخ إنشاء الطلب")),
        new Definition("payment-refund-activity", "حركة السداد والاسترداد",
            List.of(f("orderNumber", "رقم الطلب"), f("eventType", "نوع الحركة"),
                f("occurredAt", "تاريخ الحركة"), f("actor", "المنفذ"),
                f("gross", "المبلغ")),
            List.of(f("grossCollections", "إجمالي المقبوضات"),
                f("refundOutflow", "إجمالي الاستردادات"), f("netCollections", "صافي الحركة")),
            m("actorId", "المنفذ", "eventType", "نوع الحركة", "orderId", "الطلب"),
            m("event", "تاريخ السداد أو الاسترداد الفعلي")),
        new Definition("sales-by-employee", "المبيعات حسب الموظف",
            List.of(f("creator", "الموظف"), f("orderCount", "عدد الطلبات"),
                f("createdValue", "قيمة الطلبات المنشأة"), f("issuedValue", "القيمة المصدرة"),
                f("paidValue", "المدفوع حالياً"), f("pendingValue", "المعلق"),
                f("refundedValue", "المسترد"), f("discount", "الخصومات")),
            List.of(f("orderCount", "مجموع الطلبات"), f("createdValue", "مجموع القيمة المنشأة"),
                f("issuedValue", "مجموع القيمة المصدرة"), f("paidValue", "مجموع المدفوع"),
                f("pendingValue", "مجموع المعلق"), f("refundedValue", "مجموع المسترد"),
                f("discount", "مجموع الخصومات")),
            m("creatorId", "الموظف", "status", "حالة الطلب", "itemId", "الصنف"),
            m("creation", "تاريخ إنشاء الطلب", "issue", "تاريخ إصدار الفاتورة")),
        new Definition("products-services", "المنتجات والخدمات",
            List.of(f("item", "الصنف"), f("category", "التصنيف"), f("unit", "الوحدة"),
                f("quantity", "الكمية"), f("net", "الصافي"), f("vat", "الضريبة"),
                f("gross", "الإجمالي"), f("discount", "الخصم")),
            List.of(f("quantityByUnit", "الكمية حسب الوحدة"), f("net", "مجموع الصافي"),
                f("vat", "مجموع الضريبة"), f("gross", "مجموع الإجمالي"),
                f("discount", "مجموع الخصم")),
            m("itemId", "الصنف", "categoryId", "التصنيف", "status", "حالة الطلب",
                "creatorId", "المنشئ"),
            m("creation", "تاريخ إنشاء الطلب", "issue", "تاريخ إصدار الفاتورة")),
        new Definition("internal-vat", "ملخص ضريبة القيمة المضافة الداخلي (بيانات تشغيلية)",
            List.of(f("source", "مصدر القيمة"), f("net", "الصافي"), f("vat", "الضريبة"),
                f("gross", "الإجمالي")),
            List.of(f("issuedNet", "صافي الفواتير المصدرة أصلاً"), f("issuedVat", "ضريبة الفواتير المصدرة أصلاً"),
                f("paidNet", "صافي السداد المسجل"), f("paidVat", "ضريبة السداد المسجل"),
                f("refundedNet", "صافي الاسترداد المسجل"), f("refundedVat", "ضريبة الاسترداد المسجل"),
                f("currentIssuedNet", "صافي الفواتير المصدرة غير المستردة حالياً"),
                f("currentIssuedVat", "ضريبة الفواتير المصدرة غير المستردة حالياً")),
            m(), m("issue", "تاريخ إصدار الفاتورة", "event", "تاريخ السداد أو الاسترداد الفعلي")),
        new Definition("task-overview", "نظرة عامة على المهام",
            List.of(f("taskNumber", "رقم المهمة"), f("status", "الحالة"),
                f("creator", "المنشئ"), f("technician", "الفني"),
                f("option", "خيار التطبيق"), f("failureReason", "سبب الفشل"),
                f("createdAt", "تاريخ الإنشاء"), f("startedAt", "تاريخ البدء"),
                f("endedAt", "تاريخ الانتهاء"),
                f("queueWaitSeconds", "زمن الانتظار بالثواني"),
                f("executionSeconds", "مدة التنفيذ بالثواني")),
            List.of(f("distinctTaskCount", "عدد المهام المميزة"),
                f("createdCount", "الجديدة"), f("inProgressCount", "قيد التنفيذ"),
                f("completedCount", "المكتملة"), f("failedCount", "الفاشلة")),
            m("status", "حالة المهمة", "creatorId", "المنشئ",
                "technicianId", "الفني", "option", "خيار التطبيق"),
            m("creation", "تاريخ إنشاء المهمة", "start", "تاريخ بدء المهمة",
                "finish", "تاريخ انتهاء المهمة")),
        new Definition("technician-activity", "نشاط الفنيين",
            List.of(f("technician", "الفني"), f("startedCount", "المهام المبدوءة"),
                f("completedCount", "المهام المكتملة"), f("failedCount", "المهام الفاشلة"),
                f("activeCount", "المهام النشطة"), f("meanDuration", "متوسط مدة التنفيذ"),
                f("medianDuration", "وسيط مدة التنفيذ"),
                f("meanQueueWait", "متوسط زمن الانتظار")),
            List.of(f("startedCount", "مجموع المبدوءة"), f("completedCount", "مجموع المكتملة"),
                f("failedCount", "مجموع الفاشلة"), f("activeCount", "مجموع النشطة")),
            m("technicianId", "الفني", "outcome", "النتيجة"),
            m("start", "تاريخ البدء الفعلي", "finish", "تاريخ الانتهاء الفعلي"))
    );

    private static final Map<String, Definition> BY_KEY;
    static {
        Map<String, Definition> indexed = new LinkedHashMap<>();
        for (Definition definition : DEFINITIONS) {
            if (indexed.put(definition.key(), definition) != null) throw new IllegalStateException("Duplicate report key");
        }
        if (indexed.size() != 8) throw new IllegalStateException("Expected eight report families");
        BY_KEY = Map.copyOf(indexed);
    }

    public List<Definition> all() { return DEFINITIONS; }
    public Definition require(String key) {
        Definition found = BY_KEY.get(key);
        if (found == null) throw BusinessRuleException.notFound("REPORT_NOT_FOUND", "نوع التقرير غير معروف.");
        return found;
    }
    public Set<String> keys() { return BY_KEY.keySet(); }
}
