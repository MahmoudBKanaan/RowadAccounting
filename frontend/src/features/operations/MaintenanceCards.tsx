import type { MaintenanceQueue, MaintenanceStatus } from "./operationsApi";
import { currentMeasurement } from "./operationsPresentation";
import { formatRiyadhDateTime } from "../../shared/format/dates";

const number = (value: number | null | undefined) => value != null && Number.isSafeInteger(value) && value >= 0
  ? new Intl.NumberFormat("ar-SA").format(value) : "غير متاح";
const date = (value: string | null | undefined) => value ? `${formatRiyadhDateTime(value)} (الرياض)` : "غير متاح";
const valid = (values: (number | null | undefined)[]) => values.every(value => value != null && Number.isSafeInteger(value) && value >= 0);
function Queue({ title, data, now }: { title: string; data: MaintenanceQueue | undefined; now: number }) {
  const current = currentMeasurement(data?.availability, data?.measuredAtUtc, now, 15_000)
    && valid([data?.pending, data?.retrying, data?.expiredLeases, data?.overdueDueWork]);
  const tone = !current ? "warning" : (data!.expiredLeases! > 0 || data!.overdueDueWork! > 0) ? "danger"
    : data!.retrying! > 0 ? "warning" : "neutral";
  return <section className="operations-card" aria-label={title}><h2>{title}</h2>
    <span className={`operations-pill operations-pill--${tone}`} role="status">
      {!current ? "القياس غير متاح أو قديم" : tone === "danger" || tone === "warning"
        ? "يوجد تأخر أو إعادة محاولة تحتاج مراجعة" : "قياس حالي لقائمة العمل"}</span>
    <dl className="operations-facts">
      {[["عمل غير مكتمل", data?.pending], ["إعادة محاولة", data?.retrying], ["حجوزات منتهية", data?.expiredLeases],
        ["متأخر عن موعده بخمس دقائق", data?.overdueDueWork]].map(([label, value]) =>
        <div className="operations-facts__item" key={String(label)}><dt>{label}</dt>
          <dd>{current ? number(value as number | null | undefined) : "غير متاح"}</dd></div>)}
      <div className="operations-facts__item"><dt>أقدم عمل غير مكتمل</dt><dd>{date(data?.oldestPendingAtUtc)}</dd></div>
      <div className="operations-facts__item"><dt>آخر قياس</dt><dd>{date(data?.measuredAtUtc)}</dd></div>
    </dl><p className="operations-card__notice">قد توقف الصيانة العمل مؤقتاً. إعادة جدولة تنظيف ملف محتفظ به لا تعني فقدانه؛ راجع السبب في السجل المحمي.</p>
  </section>;
}

export function MaintenanceCards({ data, now }: { data: MaintenanceStatus | undefined; now: number }) {
  const expiry = data?.expiry, db = data?.database;
  const expiryCurrent = currentMeasurement(expiry?.availability, expiry?.measuredAtUtc, now, 15_000);
  const dbCurrent = currentMeasurement(db?.availability, db?.measuredAtUtc, now, 15_000);
  const expiryFields = [["رفع مؤقت انتهت صلاحيته", expiry?.uploads], ["مدخلات تقارير منتهية", expiry?.reportDatasets],
    ["مخرجات تقارير منتهية", expiry?.reportArtifacts], ["نتائج إعادة طلب مكتملة منتهية", expiry?.completedIdempotency],
    ["طلبات غير مكتملة منتهية تحتاج تحقيقاً", expiry?.expiredInProgressIdempotency], ["أحداث توصيل تجاوزت سبعة أيام", expiry?.deliveryEvents]] as const;
  const expiryKnown = expiryCurrent && valid(expiryFields.map(([, value]) => value));
  const backlog = expiryKnown && expiryFields.some(([, value]) => value! > 0);
  return <>
    <Queue title="تنظيف الملفات" data={data?.fileCleanup} now={now} />
    <Queue title="توصيل الأحداث" data={data?.eventDelivery} now={now} />
    <section className="operations-card" aria-label="انتهاء البيانات المؤقتة"><h2>انتهاء البيانات المؤقتة</h2>
      <span className={`operations-pill operations-pill--${!expiryKnown || backlog ? "warning" : "neutral"}`} role="status">
        {!expiryKnown ? "قياس الانتهاء غير متاح أو قديم" : backlog ? "توجد بيانات منتهية تحتاج متابعة دورة التنظيف" : "لا توجد بيانات منتهية في القياس الحالي"}</span>
      <dl className="operations-facts">{expiryFields.map(([label, value]) => <div className="operations-facts__item" key={label}>
        <dt>{label}</dt><dd>{expiryKnown ? number(value) : "غير متاح"}</dd></div>)}
        <div className="operations-facts__item"><dt>آخر قياس</dt><dd>{date(expiry?.measuredAtUtc)}</dd></div></dl>
      <p className="operations-card__notice">الصلاحية لا تضمن الحذف الفوري. الملفات المرتبطة محفوظة، وأحداث التوصيل ليست أرشيف تدقيق مالي. لا تُحذف سجلات مالية أو قرارات مراجعة هنا.</p>
    </section>
    <section className="operations-card" aria-label="صيانة قاعدة البيانات"><h2>صيانة قاعدة البيانات</h2>
      <span className={`operations-pill operations-pill--${!dbCurrent || db?.autovacuumEnabled == null ? "warning" : db.autovacuumEnabled ? "neutral" : "danger"}`} role="status">
        {!dbCurrent ? "إحصاءات الصيانة غير متاحة أو قديمة" : db?.autovacuumEnabled === true ? "التنظيف التلقائي مفعّل؛ راجع قياسات الجداول"
          : db?.autovacuumEnabled === false ? "التنظيف التلقائي معطل" : "إعداد التنظيف التلقائي غير معروف"}</span>
      <dl className="operations-facts">
        {[["أكبر عمر معاملات مقاس", db?.maximumTransactionAge], ["حد التجميد المضبوط", db?.freezeMaxAge],
          ["صفوف ميتة تقديرية", db?.estimatedDeadTuples], ["عدد الجداول", db?.tableCount],
          ["جداول بلا رصد تنظيف", db?.tablesWithoutVacuumObservation]].map(([label, value]) =>
          <div className="operations-facts__item" key={String(label)}><dt>{label}</dt><dd>{dbCurrent ? number(value as number | null | undefined) : "غير متاح"}</dd></div>)}
        {[["أحدث تنظيف مرصود", db?.lastVacuumAtUtc], ["أحدث تحليل مرصود", db?.lastAnalyzeAtUtc],
          ["إعادة ضبط الإحصاءات", db?.statisticsResetAtUtc], ["آخر قياس", db?.measuredAtUtc]].map(([label, value]) =>
          <div className="operations-facts__item" key={label}><dt>{label}</dt><dd>{date(value)}</dd></div>)}
      </dl><p className="operations-card__notice">الأعداد تقديرية وقد تتأخر الإحصاءات. أحدث تنظيف لا يثبت تنظيف جميع الجداول؛ غياب الوقت يبقى غير معروف. هذه قراءة فقط ولا تنفذ صيانة.</p>
    </section>
  </>;
}
