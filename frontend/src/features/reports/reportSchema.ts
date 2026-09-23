import type { ReportKey } from "./reportsApi";

export type Filter = { key: string; label: string; type?: "date" | "select";
  options?: readonly (readonly [string, string])[] };
export type ReportConfig = { key: ReportKey; label: string; dateBases: readonly (readonly [string, string])[];
  filters: readonly Filter[]; chart: readonly string[]; note: string };
const statuses = [["PENDING_PAYMENT", "بانتظار السداد"], ["PAID", "مدفوع"],
  ["REFUNDED", "مسترد"]] as const;
const taskStatuses = [["CREATED", "جديدة"], ["IN_PROGRESS", "قيد التنفيذ"],
  ["COMPLETED", "مكتملة"], ["FAILED", "فاشلة"]] as const;
const options = [["CLEAR_ACRYLIC", "أكريليك شفاف"], ["METAL_BOARD", "لوح معدني"],
  ["CUSTOMER_WALL", "جدار العميل"], ["VINYL_BOARD", "لوح فينيل"],
  ["FOREX", "فوركس"], ["WHITE_ACRYLIC", "أكريليك أبيض"],
  ["BLACK_ACRYLIC", "أكريليك أسود"]] as const;
const creation = [["creation", "تاريخ إنشاء الطلب"]] as const;
const creationIssue = [["creation", "تاريخ إنشاء الطلب"],
  ["issue", "تاريخ إصدار الفاتورة"]] as const;
const creator = { key: "creatorId", label: "منشئ الطلب" };
const item = { key: "itemId", label: "معرّف الصنف" };
const orderStatus = { key: "status", label: "حالة الطلب الحالية",
  type: "select", options: statuses } as const;

export const reportConfigs: readonly ReportConfig[] = [
  { key: "order-register", label: "سجل الطلبات", dateBases: creation,
    filters: [orderStatus, creator, { key: "customer", label: "اسم العميل" },
      { key: "customerPhone", label: "جوال العميل" },
      { key: "number", label: "رقم الطلب" }, item,
      { key: "issueState", label: "حالة الإصدار", type: "select",
        options: [["ISSUED", "صدرت"], ["UNISSUED", "لم تصدر"]] }],
    chart: ["gross", "net", "vat"],
    note: "تصفية الصنف تختار الطلبات المطابقة، ويظهر إجمالي كل طلب بالكامل." },
  { key: "current-financial-position", label: "المركز المالي الحالي", dateBases: creation,
    filters: [creator, item], chart: ["pendingBalance", "currentlyPaid", "recordedRefunds"],
    note: "قيم الحالة الحالية ليست مقبوضات نقدية ولا أرباحاً؛ لا يُطرح الاسترداد من المدفوع حالياً مرة ثانية." },
  { key: "payment-refund-activity", label: "حركة السداد والاسترداد",
    dateBases: [["event", "تاريخ السداد أو الاسترداد الفعلي"]],
    filters: [{ key: "actorId", label: "معرّف منفذ الحركة" },
      { key: "eventType", label: "نوع الحركة", type: "select",
        options: [["PAYMENT", "سداد"], ["REFUND", "استرداد"]] },
      { key: "orderId", label: "معرّف الطلب" }],
    chart: ["grossCollections", "refundOutflow", "netCollections"],
    note: "تعرض الحركة بتاريخها الفعلي، ومنفذ التأكيد مستقل عن منشئ الطلب؛ قد يكون صافي فترة الاسترداد سالباً." },
  { key: "sales-by-employee", label: "المبيعات حسب الموظف", dateBases: creationIssue,
    filters: [creator, orderStatus, item], chart: ["createdValue", "issuedValue", "paidValue"],
    note: "تنسب الطلبات إلى منشئها. قيم السداد والمعلق والاسترداد تمثل الحالة الحالية للمجموعة المختارة." },
  { key: "products-services", label: "المنتجات والخدمات", dateBases: creationIssue,
    filters: [item, { key: "categoryId", label: "معرّف التصنيف" }, orderStatus, creator],
    chart: ["net", "vat", "gross"],
    note: "تجمع البنود المطابقة فقط من اللقطات المحفوظة؛ تعرض الكميات لكل وحدة على حدة." },
  { key: "internal-vat", label: "ملخص ضريبة القيمة المضافة الداخلي",
    dateBases: [["issue", "تاريخ إصدار الفاتورة"],
      ["event", "تاريخ السداد أو الاسترداد الفعلي"]], filters: [],
    chart: ["issuedVat", "paidVat", "refundedVat", "currentIssuedVat"],
    note: "بيانات تشغيلية داخلية، وليست إقراراً ضريبياً نظامياً. القيم الأصلية والتخصيصات والحالة الحالية مقاييس مستقلة." },
  { key: "task-overview", label: "نظرة عامة على المهام",
    dateBases: [["creation", "تاريخ إنشاء المهمة"], ["start", "تاريخ بدء المهمة"],
      ["finish", "تاريخ انتهاء المهمة"]],
    filters: [{ key: "status", label: "حالة المهمة", type: "select", options: taskStatuses },
      { key: "creatorId", label: "منشئ المهمة" },
      { key: "technicianId", label: "معرّف الفني" },
      { key: "option", label: "خيار التطبيق", type: "select", options }],
    chart: ["createdCount", "inProgressCount", "completedCount", "failedCount"],
    note: "كل مهمة تُحسب مرة واحدة. مجموعات خيارات التطبيق متداخلة وغير قابلة للجمع." },
  { key: "technician-activity", label: "نشاط الفنيين",
    dateBases: [["start", "تاريخ البدء الفعلي"], ["finish", "تاريخ الانتهاء الفعلي"]],
    filters: [{ key: "technicianId", label: "معرّف الفني" },
      { key: "outcome", label: "النتيجة", type: "select",
        options: [["COMPLETED", "مكتملة"], ["FAILED", "فاشلة"]] }],
    chart: ["startedCount", "completedCount", "failedCount", "activeCount"],
    note: "الانتظار من الإنشاء إلى البدء، والتنفيذ من البدء إلى الانتهاء. النشطة بلا مدة تنفيذ مكتملة." },
];

export function reportConfig(key: string | undefined): ReportConfig | undefined {
  return reportConfigs.find((config) => config.key === key);
}

/** Preserve only period inputs that the next report can interpret unchanged. */
export function navigationFilters(current: URLSearchParams, target: ReportConfig): URLSearchParams {
  const next = new URLSearchParams();
  for (const key of ["from", "to"]) {
    const value = current.get(key);
    if (value) next.set(key, value);
  }
  const basis = current.get("dateBasis");
  if (basis && target.dateBases.some(([key]) => key === basis)) next.set("dateBasis", basis);
  return next;
}
