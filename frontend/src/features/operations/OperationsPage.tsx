import { useQuery } from "@tanstack/react-query";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { useSession } from "../../app/SessionProvider";
import { getOperationsStatus } from "./operationsApi";

const backupLabels: Record<string, string> = {
  NOT_CONFIGURED: "لم يُضبط مصدر حالة النسخ الاحتياطي",
  UNAVAILABLE: "تعذر قراءة حالة النسخ الاحتياطي الموثوقة",
  NEVER: "لم تنجح أي نسخة احتياطية بعد",
  RUNNING: "النسخ الاحتياطي جارٍ",
  STALE: "لم تتحدث محاولة النسخ الجارية منذ أكثر من ٦ ساعات؛ تحقق من المضيف",
  FAILED: "فشلت آخر محاولة نسخ احتياطي",
  SUCCEEDED: "اكتملت آخر محاولة نسخ احتياطي",
};
const restoreLabels: Record<string, string> = {
  NOT_PERFORMED: "لم يُنفّذ اختبار استعادة بعد",
  PASSED: "نجح آخر اختبار استعادة",
  FAILED: "فشل آخر اختبار استعادة",
};
const clockLabels: Record<string, string> = {
  NONE: "لم تُرصد مشكلة في الساعة",
  HOST_CLOCK_BACKWARDS: "رجعت ساعة الخادم إلى الخلف",
  HOST_CLOCK_JUMP: "تغيّرت ساعة الخادم فجأة",
  APP_DATABASE_CLOCK_SKEW: "يوجد فرق ملحوظ بين ساعة التطبيق وقاعدة البيانات",
  TASK_END_BEFORE_START: "رُصد وقت انتهاء مهمة قبل وقت بدئها",
};
const diskLabels: Record<string, string> = {
  NORMAL: "السعة ضمن الحدود المراقبة",
  WARNING: "تحذير سعة التخزين",
  CRITICAL: "سعة التخزين حرجة",
  BLOCKED: "رفع الملفات الجديدة موقوف لحماية المساحة المحجوزة",
};
const hostLabels: Record<string, string> = {
  NOT_CONFIGURED: "لم يُضبط ملف فحص المضيف؛ المعروض قياس وحدة الملفات المتاحة للتطبيق فقط",
  UNAVAILABLE: "تعذر التحقق من فحص المضيف؛ رفع الملفات موقوف احتياطياً",
  STALE: "فحص المضيف قديم؛ يجب إعادته قبل رفع ملفات جديدة",
  CURRENT: "فحص المضيف المحلي حديث",
};
const operatorClockLabels: Record<string, string> = {
  NOT_CHECKED: "لم يُسجل فحص لساعة المضيف",
  PASSED: "نجح آخر فحص محلي لساعة المضيف",
  DRIFT: "رصد المشغّل انحرافاً في ساعة المضيف؛ راجع الساعة قبل متابعة العمل",
  BACKWARDS: "رصد المشغّل رجوع ساعة المضيف إلى الخلف؛ راجع التسلسل الزمني",
};

function bytes(value: number): string {
  if (value < 0 || !Number.isFinite(value)) return "غير متاح";
  return `${(value / 1_000_000_000).toFixed(1)} غيغابايت`;
}

function measuredBytes(value: number, hostTotal: number): string {
  return hostTotal > 0 ? bytes(value) : "غير متاح";
}

function at(value: string | null): string {
  return value ? `${formatRiyadhDateTime(value)} (الرياض)` : "لا يوجد وقت نجاح مسجل";
}

function successAge(seconds: number | null): string {
  if (seconds === null || !Number.isFinite(seconds)) return "لم تنجح أي نسخة بعد";
  const minutes = Math.ceil(Math.max(0, seconds) / 60);
  const hours = Math.floor(minutes / 60);
  const remainder = minutes % 60;
  const number = new Intl.NumberFormat("ar-SA");
  if (hours === 0) return `${number.format(minutes)} دقيقة`;
  return `${number.format(hours)} ساعة${remainder ? ` و${number.format(remainder)} دقيقة` : ""}`;
}

export function OperationsPage() {
  const { me } = useSession();
  const query = useQuery({ queryKey: ["operations", me?.id],
    queryFn: ({ signal }) => getOperationsStatus(signal), enabled: Boolean(me),
    retry: false, refetchInterval: 60_000 });
  const state = query.data;
  return <section aria-labelledby="operations-title">
    <h1 id="operations-title">حالة النظام والنسخ الاحتياطي</h1>
    <p>ملخص قراءة فقط من التطبيق وملف حالة محلي محدود. وجود مهمة مجدولة لا يعني نجاح النسخ.</p>
    <button type="button" onClick={() => void query.refetch()}>تحديث الحالة</button>
    {query.isPending && <p>جارٍ قراءة الحالة…</p>}
    {query.isError && <p role="alert">تعذر قراءة حالة النظام. حاول التحديث لاحقاً.</p>}
    {state && <>
      <p>آخر رصد: {at(state.observedAtUtc)}</p>
      <section aria-labelledby="readiness-title"><h2 id="readiness-title">جاهزية التطبيق</h2>
        <p role="status">{state.appReadiness === "UP" ? "التطبيق جاهز" : "التطبيق غير جاهز"}</p>
        <dl><dt>قاعدة البيانات</dt><dd>{state.database === "UP" ? "متصلة" : "غير متاحة"}</dd>
          <dt>الترحيلات</dt><dd>{state.migrations === "UP" ? "سليمة" : "تحتاج مراجعة"}</dd>
          <dt>وضع الصيانة</dt><dd>{state.maintenanceBlocked
            ? "الكتابة متوقفة للصيانة" : "لا توجد صيانة تمنع الكتابة"}</dd></dl>
      </section>
      <section aria-labelledby="disk-title"><h2 id="disk-title">سعة التخزين</h2>
        <p role="status">{diskLabels[state.disk.level] ?? "تعذر تحديد مستوى التخزين"}</p>
        {state.disk.warningAr && <p role="alert">{state.disk.warningAr}</p>}
        <p role="status">{hostLabels[state.host.availability] ?? "فحص المضيف غير معروف"}</p>
        <dl><dt>سعة قرص المضيف أو وحدة الملفات</dt><dd>{measuredBytes(state.disk.totalBytes, state.disk.totalBytes)}</dd>
          <dt>المساحة المتاحة عليه</dt><dd>{measuredBytes(state.disk.usableBytes, state.disk.totalBytes)}</dd>
          <dt>سعة وحدة ملفات الرفع</dt><dd>{measuredBytes(state.disk.uploadTotalBytes, state.disk.uploadTotalBytes)}</dd>
          <dt>المتاح لوحدة ملفات الرفع</dt><dd>{measuredBytes(state.disk.uploadUsableBytes, state.disk.uploadTotalBytes)}</dd>
          <dt>احتياطي النظام المطلوب</dt><dd>{bytes(state.disk.hostReserveBytes)}</dd>
          <dt>تقدير مساحة النسخ</dt><dd>{bytes(state.disk.backupForecastBytes)}</dd>
          <dt>حجم قاعدة البيانات</dt><dd>{measuredBytes(state.disk.databaseBytes, state.disk.totalBytes)}</dd>
          <dt>حجم الملفات المؤقتة</dt><dd>{measuredBytes(state.disk.stagedBytes, state.disk.totalBytes)}</dd>
          <dt>حجم الملفات النهائية</dt><dd>{measuredBytes(state.disk.finalizedBytes, state.disk.totalBytes)}</dd></dl>
      </section>
      <section aria-labelledby="clock-title"><h2 id="clock-title">الساعة</h2>
        <p role="status">{clockLabels[state.clock.anomalyCode] ?? "رُصد تغير غير معروف في الساعة"}</p>
        {state.clock.anomalyObservedAtUtc && <p>آخر رصد للمشكلة: {at(state.clock.anomalyObservedAtUtc)}</p>}
        <p role={state.host.clockState === "DRIFT" || state.host.clockState === "BACKWARDS"
          ? "alert" : "status"}>{operatorClockLabels[state.host.clockState] ?? "فحص الساعة غير معروف"}</p>
        {state.host.checkedAtUtc && <p>آخر فحص محلي: {at(state.host.checkedAtUtc)}</p>}
      </section>
      <section aria-labelledby="backup-title"><h2 id="backup-title">النسخ الاحتياطي</h2>
        <p role="status">{backupLabels[state.backup.backupState] ?? "حالة النسخ غير معروفة"}</p>
        {state.backup.backupState === "FAILED" && <p role="alert">
          فشل النسخ الاحتياطي لا يلغي السجلات المحفوظة في قاعدة البيانات، لكنه يضعف نقطة الاستعادة. راجع المضيف.
        </p>}
        {state.backup.overdue && <p role="alert">مرّت أكثر من ٢٦ ساعة على آخر نسخة ناجحة.</p>}
        <dl><dt>آخر نسخة ناجحة فعلياً</dt><dd>{at(state.backup.lastSuccessfulAtUtc)}</dd>
          <dt>عمر آخر نسخة ناجحة</dt><dd>{successAge(state.backup.lastSuccessAgeSeconds)}</dd>
          <dt>آخر محاولة</dt><dd>{state.backup.lastAttemptAtUtc
            ? at(state.backup.lastAttemptAtUtc) : "لا توجد محاولة مسجلة"}</dd></dl>
      </section>
      <section aria-labelledby="restore-title"><h2 id="restore-title">اختبار الاستعادة</h2>
        <p role="status">{restoreLabels[state.backup.restoreTestState] ?? "حالة الاختبار غير معروفة"}</p>
        {state.backup.lastRestoreTestAtUtc && <p>آخر اختبار: {at(state.backup.lastRestoreTestAtUtc)}</p>}
        {state.backup.lastRestoreTestDurationSeconds != null &&
          <p>المدة المقاسة: {Math.ceil(state.backup.lastRestoreTestDurationSeconds / 60)} دقيقة</p>}
        {state.backup.lastRestoreTestCutoffUtc &&
          <p>حد البيانات المستعادة: {at(state.backup.lastRestoreTestCutoffUtc)}</p>}
        {state.backup.lastRestoreTestOperator &&
          <p>المشغّل: {state.backup.lastRestoreTestOperator}</p>}
        {state.backup.nextRestoreTestAtUtc && state.backup.nextRestoreTestOwner &&
          <p>التمرين القادم: {at(state.backup.nextRestoreTestAtUtc)} — {state.backup.nextRestoreTestOwner}</p>}
      </section>
    </>}
  </section>;
}
