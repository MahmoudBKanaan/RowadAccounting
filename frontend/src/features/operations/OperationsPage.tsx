import { useQuery } from "@tanstack/react-query";
import { useEffect, useState, type ReactNode } from "react";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { useSession } from "../../app/SessionProvider";
import { getOperationsStatus, startBackup, verifyBackupRestore, type OperationalJobs } from "./operationsApi";
import { certificateTone, currentMeasurement, jobsCurrent, jobsTone, operationsFresh } from "./operationsPresentation";
import "./operations.css";
import { MaintenanceCards } from "./MaintenanceCards";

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
const failureLabels: Record<string, string> = {
  STATUS_UNAVAILABLE: "تعذر التحقق من سبب الفشل؛ راجع سجل المضيف المحمي",
  DOCKER_UNAVAILABLE: "محرك Docker غير متاح للمهمة المجدولة",
  BACKUP_FAILED: "فشل التقاط النسخة أو التحقق منها؛ التفاصيل في سجل المضيف المحمي",
  NEW_POINT_NOT_VERIFIED: "لم تُنشر نقطة استعادة جديدة موثقة بعد محاولة النسخ",
  RETENTION_FAILED: "فشل الاحتفاظ بعد النسخ؛ راجع سجل المضيف، وتحقق من النقطة المنشورة",
  BACKUP_FAILED_DETAILS_UNAVAILABLE: "فشلت محاولة النسخ؛ لم يُسجل سبب تفصيلي قابل للعرض",
  BACKUP_RUNNING_STALE: "تجاوزت المحاولة الجارية ٦ ساعات دون تحديث موثوق",
};
const backupDiskLabels: Record<string, string> = {
  NOT_CONFIGURED: "لم يُضبط قياس قسم النسخ الاحتياطي",
  UNAVAILABLE: "تعذر قراءة سعة قسم النسخ الاحتياطي",
  STALE: "قياس قسم النسخ الاحتياطي قديم",
  CURRENT: "سعة قسم النسخ الاحتياطي مقاسة حديثاً",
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
  return value ? `${formatRiyadhDateTime(value)} (الرياض)` : "غير متاح";
}

function successAge(seconds: number | null | undefined): string {
  if (seconds == null || !Number.isFinite(seconds)) return "غير متاح؛ لا توجد نقطة استعادة موثقة";
  const minutes = Math.ceil(Math.max(0, seconds) / 60);
  const hours = Math.floor(minutes / 60);
  const remainder = minutes % 60;
  const number = new Intl.NumberFormat("ar-SA");
  if (hours === 0) return `${number.format(minutes)} دقيقة`;
  return `${number.format(hours)} ساعة${remainder ? ` و${number.format(remainder)} دقيقة` : ""}`;
}

type StatusTone = "positive" | "warning" | "danger" | "neutral";

function StatusPill({ tone, children }: { tone: StatusTone; children: ReactNode }) {
  return <span className={`operations-pill operations-pill--${tone}`} role="status">
    <span className="operations-pill__dot" aria-hidden="true" />{children}
  </span>;
}

function CardIcon({ kind }: { kind: "backup" | "disk" | "clock" | "restore" }) {
  const paths = {
    backup: <><path d="M12 3a9 9 0 1 0 8.5 12" /><path d="M12 8v5l3 2" />
      <path d="M17 3h4v4" /><path d="M21 3l-4 4" /></>,
    disk: <><rect x="3" y="5" width="18" height="14" rx="3" />
      <path d="M3 12h18" /><path d="M8 15.5h.01M12 15.5h.01" /></>,
    clock: <><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></>,
    restore: <><path d="M4 12a8 8 0 1 1 2.2 5.5" /><path d="M4 5v7h7" />
      <path d="M9 12l2 2 4-4" /></>,
  };
  return <span className="operations-card__icon" aria-hidden="true"><svg viewBox="0 0 24 24"
    fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round"
    strokeLinejoin="round">{paths[kind]}</svg></span>;
}

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return <div className="operations-facts__item"><dt>{label}</dt><dd>{children}</dd></div>;
}

function count(value: number | null | undefined, available = true): string {
  return available && value != null && Number.isSafeInteger(value) && value >= 0
    ? new Intl.NumberFormat("ar-SA").format(value) : "غير متاح";
}

function JobCard({ title, jobs, configured, now }: {
  title: string; jobs: OperationalJobs | undefined; configured: boolean; now: number;
}) {
  const current = jobsCurrent(jobs, now);
  const tone = jobsTone(jobs, configured, now);
  return <section className="operations-card" aria-label={title}>
    <h2>{title}</h2>
    <StatusPill tone={tone}>{!current ? "تعذر قياس حالة العمل الحالية"
      : !configured ? "تهيئة المعالجة غير متاحة"
        : tone === "danger" ? "يوجد فشل أو عمل متأخر يحتاج مراجعة"
          : tone === "warning" ? "توجد إعادة محاولة تحتاج متابعة"
            : tone === "neutral" ? "يوجد عمل قيد المعالجة" : "لا توجد مؤشرات فشل أو تأخر في السجلات الحالية"}</StatusPill>
    <dl className="operations-facts operations-facts--columns">
      <Fact label="مهام فاشلة حالياً">{count(jobs?.failed, current)}</Fact>
      <Fact label="إعادة محاولة">{count(jobs?.retrying, current)}</Fact>
      <Fact label="في قائمة الانتظار">{count(jobs?.queued, current)}</Fact>
      <Fact label="قيد التنفيذ">{count(jobs?.running, current)}</Fact>
      <Fact label="انتهت مهلة حجزها">{count(jobs?.expiredLeases, current)}</Fact>
      <Fact label="متأخرة عن موعد المعالجة بخمس دقائق">{count(jobs?.overdueDueWork, current)}</Fact>
      <Fact label="آخر قياس">{at(jobs?.measuredAtUtc ?? null)}</Fact>
      <Fact label="أقدم عمل نشط">{at(jobs?.oldestActiveAtUtc ?? null)}</Fact>
      <Fact label="آخر تحديث لعمل سجل فشلاً">{at(jobs?.lastProblemUpdateAtUtc ?? null)}</Fact>
    </dl>
    <p className="operations-card__notice">توفر التهيئة لا يثبت نجاح تحويل جديد. أثناء الصيانة قد يتأخر العمل؛ راجع حالته وموعده.</p>
  </section>;
}

export function OperationsPage() {
  const { me } = useSession();
  const [submitting, setSubmitting] = useState(false);
  const [commandError, setCommandError] = useState("");
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1_000);
    return () => window.clearInterval(timer);
  }, []);
  const query = useQuery({ queryKey: ["operations", me?.id],
    queryFn: ({ signal }) => getOperationsStatus(signal), enabled: Boolean(me),
    retry: false, refetchInterval: 5_000 });
  const fresh = operationsFresh(query.data, query.isError, query.dataUpdatedAt, now);
  const state = fresh ? query.data : undefined;
  const ready = state?.appReadiness === "UP" && state.database === "UP"
    && state.migrations === "UP" && !state.maintenanceBlocked;
  const backupTone: StatusTone = state?.backup.backupState === "SUCCEEDED"
    && Boolean(state.backup.lastVerifiedSnapshotId) && !state.backup.failureReasonCode
    && Number.isFinite(Date.parse(state.backup.lastVerifiedCutoffUtc ?? ""))
    && state.backup.backupAgeSeconds != null && Number.isFinite(state.backup.backupAgeSeconds)
    && state.backup.backupAgeSeconds >= 0 && state.backup.backupAgeSeconds < 22 * 3600
    && !state.backup.approachingTolerance && !state.backup.toleranceExceeded && !state.backup.overdue
    ? "positive" : state?.backup.toleranceExceeded || Boolean(state?.backup.failureReasonCode)
      || state?.backup.backupState === "FAILED" || state?.backup.backupState === "STALE"
      ? "danger" : state?.backup.backupState === "RUNNING" ? "neutral" : "warning";
  const diskTone: StatusTone = state?.disk.level === "NORMAL"
    ? state.host.availability === "CURRENT" ? "positive" : "warning"
    : state?.disk.level === "WARNING" ? "warning" : "danger";
  const clockTone: StatusTone = state?.clock.anomalyCode !== "NONE"
    || ["DRIFT", "BACKWARDS"].includes(state?.host.clockState ?? "") ? "danger"
    : state?.host.availability === "CURRENT" && state.host.clockState === "PASSED" ? "positive" : "warning";
  const restoreTone: StatusTone = state?.backup.restoreTestState === "PASSED"
    && (state.backup.lastRestoreTestDurationSeconds ?? 0) > 0
    && Number.isFinite(Date.parse(state.backup.lastRestoreTestAtUtc ?? ""))
    && Number.isFinite(Date.parse(state.backup.lastRestoreTestCutoffUtc ?? ""))
    && Date.parse(state.backup.nextRestoreTestAtUtc ?? "") > now
    && !state.backup.restoreVerificationOverdue ? "positive"
    : state?.backup.restoreTestState === "FAILED" ? "danger"
      : "warning";
  const logins = state?.work?.logins;
  const loginsCurrent = currentMeasurement(logins?.availability, logins?.measuredAtUtc, now, 15_000)
    && [logins?.failuresInActiveIpWindows, logins?.blockedIpWindows, logins?.blockedUsernameWindows]
      .every(value => value != null && Number.isSafeInteger(value) && value >= 0);
  const loginTone: StatusTone = !loginsCurrent ? "warning"
    : (logins?.blockedIpWindows ?? 0) > 0 || (logins?.blockedUsernameWindows ?? 0) > 0 ? "danger"
      : (logins?.failuresInActiveIpWindows ?? 0) > 0 ? "warning" : "positive";
  const certificate = state?.certificate;
  const certLabels: Record<string, string> = { OK: "الصلاحية المحلية ضمن المدة المراقبة",
    EXPIRED: "انتهت صلاحية شهادة محلية", RENEWAL_DUE: "اقترب موعد تجديد شهادة الخادم",
    CA_ROLLOVER_DUE: "اقترب موعد استبدال شهادة الجهة المحلية", NOT_YET_VALID: "الشهادة ليست صالحة بعد؛ راجع الساعة",
    INVALID: "تعذر التحقق من الشهادات المحلية", MISSING: "ملفات الشهادات المحلية غير متاحة" };
  const usedPercent = state && state.disk.totalBytes > 0
    ? Math.min(100, Math.max(0, (1 - state.disk.usableBytes / state.disk.totalBytes) * 100))
    : null;
  const commandActive = state?.command.state === "QUEUED" || state?.command.state === "RUNNING";
  async function runCommand(action: "BACKUP" | "RESTORE_VERIFY") {
    setSubmitting(true);
    setCommandError("");
    try {
      if (action === "BACKUP") await startBackup();
      else await verifyBackupRestore();
      await query.refetch();
    } catch (error) {
      setCommandError(error instanceof Error ? error.message : "تعذر إرسال الطلب إلى المضيف.");
    } finally { setSubmitting(false); }
  }
  return <section className="operations-page" aria-labelledby="operations-title"
    aria-busy={query.isPending}>
    <header className="operations-page__header">
      <div><p className="operations-page__eyebrow">مراقبة وتشغيل</p>
        <h1 id="operations-title">حالة النظام والنسخ الاحتياطي</h1>
        <p className="operations-page__description">حالة التطبيق والنسخ الاحتياطي مع أوامر النسخ والتحقق من الاستعادة.
          وجود مهمة مجدولة لا يعني نجاح النسخ.</p></div>
      <button className="operations-page__refresh" type="button" disabled={query.isFetching}
        onClick={() => void query.refetch()}>
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2"
          strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M20 7v5h-5M4 17v-5h5" />
          <path d="M6.4 9A7 7 0 0 1 19 12M5 12a7 7 0 0 0 12.6 3" />
        </svg>تحديث الحالة</button>
    </header>
    {query.isPending && <p className="operations-message" role="status">جارٍ قراءة الحالة…</p>}
    {query.isError && <p className="operations-message operations-message--danger" role="alert">
      تعذر قراءة حالة النظام. حاول التحديث لاحقاً.</p>}
    {query.data && !fresh && <p className="operations-message operations-message--danger" role="alert">
      بيانات الحالة السابقة قديمة أو تعذر تحديثها؛ لا تمثل حالة سليمة حالية.</p>}
    {state && <>
      <section className={`operations-readiness operations-readiness--${ready ? "positive" : "danger"}`}
        aria-labelledby="readiness-title">
        <div className="operations-readiness__main">
          <span className="operations-readiness__symbol" aria-hidden="true">{ready ? "✓" : "!"}</span>
          <div><p className="operations-card__eyebrow">نظرة عامة</p>
            <h2 id="readiness-title">جاهزية التطبيق</h2>
            <p className="operations-readiness__state" role="status">
              {ready ? "التطبيق جاهز" : "التطبيق غير جاهز"}</p>
            <p className="operations-readiness__observed">آخر رصد: {at(state.observedAtUtc)}</p>
          </div>
        </div>
        <dl className="operations-readiness__checks">
          <Fact label="قاعدة البيانات"><StatusPill tone={state.database === "UP" ? "positive" : "danger"}>
            {state.database === "UP" ? "متصلة" : "غير متاحة"}</StatusPill></Fact>
          <Fact label="الترحيلات"><StatusPill tone={state.migrations === "UP" ? "positive" : "danger"}>
            {state.migrations === "UP" ? "سليمة" : "تحتاج مراجعة"}</StatusPill></Fact>
          <Fact label="وضع الصيانة"><StatusPill tone={state.maintenanceBlocked ? "warning" : "positive"}>
            {state.maintenanceBlocked ? "الكتابة متوقفة للصيانة" : "لا توجد صيانة تمنع الكتابة"}
          </StatusPill></Fact>
        </dl>
      </section>

      <div className="operations-grid">
        <MaintenanceCards data={state.maintenance} now={now} />
        <JobCard title="تحويل المستندات" jobs={state.work?.documents}
          configured={state.work?.rendererConfiguration === "CONFIGURED"} now={now} />
        <JobCard title="تصدير التقارير" jobs={state.work?.exports}
          configured={state.work?.rendererConfiguration === "CONFIGURED"
            && state.work?.exportStorageConfiguration === "CONFIGURED"} now={now} />
        <section className="operations-card" aria-labelledby="login-signals-title">
          <h2 id="login-signals-title">محاولات الدخول الفاشلة</h2>
          <StatusPill tone={loginTone}>{!loginsCurrent ? "تعذر قياس مؤشرات الدخول الحالية"
            : loginTone === "positive" ? "لا توجد محاولات فاشلة في نوافذ الحماية الحالية"
              : "توجد محاولات فاشلة أو نوافذ حظر تحتاج متابعة"}</StatusPill>
          <dl className="operations-facts">
            <Fact label="محاولات فاشلة في نوافذ عناوين الاتصال الحالية">{count(logins?.failuresInActiveIpWindows, loginsCurrent)}</Fact>
            <Fact label="نوافذ حظر عناوين الاتصال">{count(logins?.blockedIpWindows, loginsCurrent)}</Fact>
            <Fact label="نوافذ حظر أسماء المستخدمين">{count(logins?.blockedUsernameWindows, loginsCurrent)}</Fact>
            <Fact label="آخر قياس">{at(logins?.measuredAtUtc ?? null)}</Fact>
          </dl>
          <p className="operations-card__notice">مؤشرات مجمعة لنوافذ الحماية ذات الخمس عشرة دقيقة، وليست سجل دخول كاملاً. لا تُعرض أسماء أو عناوين اتصال.</p>
        </section>
        <section className="operations-card" aria-labelledby="certificate-title">
          <h2 id="certificate-title">صلاحية الشهادات</h2>
          <StatusPill tone={certificateTone(certificate, now)}>{!currentMeasurement(certificate?.availability,
            certificate?.measuredAtUtc, now, 3_600_000) ? "قياس الشهادات غير متاح أو قديم"
              : certLabels[certificate?.state ?? ""] ?? "صلاحية الشهادات غير معروفة"}</StatusPill>
          <dl className="operations-facts">
            <Fact label="انتهاء شهادة الخادم المحلية">{at(certificate?.serverNotAfterUtc ?? null)}</Fact>
            <Fact label="انتهاء شهادة الجهة المحلية">{at(certificate?.caNotAfterUtc ?? null)}</Fact>
            <Fact label="آخر قياس محلي">{at(certificate?.measuredAtUtc ?? null)}</Fact>
          </dl>
          <p className="operations-card__notice">القياس لملفات الشهادات المحلية فقط. التحقق من الشهادة المقدمة للمتصفح وثقة الأجهزة إجراء منفصل.</p>
        </section>
        <section className="operations-card" aria-labelledby="backup-title">
          <header className="operations-card__header"><CardIcon kind="backup" />
            <div><p className="operations-card__eyebrow">حماية البيانات</p>
              <h2 id="backup-title">النسخ الاحتياطي</h2></div></header>
          <StatusPill tone={backupTone}>
            {backupLabels[state.backup.backupState] ?? "حالة النسخ غير معروفة"}</StatusPill>
          {state.backup.backupState === "FAILED" && <p className="operations-card__notice" role="alert">
            فشل النسخ الاحتياطي لا يلغي السجلات المحفوظة في قاعدة البيانات، لكنه يضعف نقطة الاستعادة. راجع المضيف.
          </p>}
          {state.backup.overdue && <p className="operations-card__notice" role="alert">
            مرّت أكثر من ٢٦ ساعة على آخر حد بيانات موثق؛ يلزم تصعيد متابعة المضيف.</p>}
          {state.backup.approachingTolerance && <p className="operations-card__notice" role="alert">
            بلغ عمر حد البيانات الموثق ٢٢ ساعة؛ اقترب الحد المقبول لفقد البيانات.</p>}
          {state.backup.toleranceExceeded && <p className="operations-card__notice" role="alert">
            تجاوز عمر حد البيانات الموثق الحد المقبول لفقد البيانات: ٢٤ ساعة.</p>}
          {!state.backup.lastVerifiedSnapshotId && <p className="operations-card__notice" role="alert">
            لا توجد هوية نقطة استعادة موثقة قابلة للعرض؛ لا يمكن تأكيد التعرض لفقد البيانات.</p>}
          <dl className="operations-facts">
            <Fact label="آخر حد بيانات موثق">{state.backup.lastVerifiedCutoffUtc
              ? at(state.backup.lastVerifiedCutoffUtc) : "غير متاح"}</Fact>
            <Fact label="معرف اللقطة الموثقة"><code dir="ltr" className="operations-snapshot-id">
              {state.backup.lastVerifiedSnapshotId ?? "غير متاح"}</code></Fact>
            <Fact label="عمر النسخة منذ حد البيانات الموثق">{successAge(state.backup.backupAgeSeconds)}</Fact>
            <Fact label="الحد المقبول لفقد البيانات">٢٤ ساعة</Fact>
            <Fact label="اكتمال آخر نسخة ناجحة">{at(state.backup.lastSuccessfulAtUtc)}</Fact>
            <Fact label="سبب الفشل المسجل">{state.backup.failureReasonCode
              ? (failureLabels[state.backup.failureReasonCode] ?? "سبب غير معروف؛ راجع سجل المضيف المحمي")
              : "لا يوجد فشل مسجل"}</Fact>
            {state.backup.failureAtUtc && <Fact label="وقت الفشل المسجل">{at(state.backup.failureAtUtc)}</Fact>}
            <Fact label="آخر محاولة">{state.backup.lastAttemptAtUtc
              ? at(state.backup.lastAttemptAtUtc) : "لا توجد محاولة مسجلة"}</Fact>
          </dl>
          <div className="operations-card__backup-actions">
            <button type="button" onClick={() => void runCommand("BACKUP")}
              disabled={submitting || commandActive || state.command.availability !== "CURRENT"}>
              إنشاء نسخة احتياطية (BACKUP)</button>
            <button type="button" onClick={() => void runCommand("RESTORE_VERIFY")}
              disabled={submitting || commandActive || state.command.availability !== "CURRENT"
                || !state.backup.lastSuccessfulAtUtc}>
              استعادة نسخة للتحقق</button>
          </div>
          {state.command.availability !== "CURRENT" && <p className="operations-card__notice">
            عامل النسخ على المضيف غير متاح؛ افحص إعداد التشغيل المحلي.</p>}
          {commandActive && <p role="status" className="operations-card__command-state">
            {state.command.action === "BACKUP" ? "إنشاء النسخة الاحتياطية" : "الاستعادة المنعزلة"}
            {state.command.state === "QUEUED" ? " في انتظار المضيف." : " قيد التنفيذ."}</p>}
          {state.command.state === "SUCCEEDED" && <p role="status" className="operations-card__command-state">
            {state.command.action === "BACKUP" ? "اكتمل النسخ والتحقق من سلامة اللقطة."
              : "اكتملت الاستعادة والتحقق في مساحة منفصلة؛ لم تُستبدل البيانات الحية."}</p>}
          {state.command.state === "FAILED" && <p role="alert" className="operations-card__notice">
            فشلت العملية الأخيرة. لم تُنشر نسخة جديدة دون تحقق؛ راجع سجل المضيف.</p>}
          {commandError && <p role="alert" className="operations-card__notice">{commandError}</p>}
          <div className="operations-card__backup-disk" aria-label="مساحة قسم النسخ الاحتياطي">
            <h3>قسم النسخ الاحتياطي</h3>
            <StatusPill tone={state.backupDisk.availability === "CURRENT" ? "positive" : "warning"}>
              {backupDiskLabels[state.backupDisk.availability] ?? "قياس غير معروف"}</StatusPill>
            {state.backupDisk.availability === "CURRENT"
              && (state.backupDisk.availableForBackupBytes <= 0
                || state.backupDisk.availableForBackupBytes < state.disk.backupForecastBytes)
              && <p className="operations-card__notice" role="alert">
                المساحة المتاحة بعد الاحتياطي لا تكفي لتقدير نسخة جديدة؛ راجع سعة المستودع.</p>}
            {state.backupDisk.availability === "CURRENT" ? <dl className="operations-facts">
              <Fact label="القسم">{state.backupDisk.partition}</Fact>
              <Fact label="السعة الكلية الفعلية">{bytes(state.backupDisk.totalBytes)}</Fact>
              <Fact label="المساحة الحرة الفعلية">{bytes(state.backupDisk.freeBytes)}</Fact>
              <Fact label="المتاح لنسخة جديدة بعد الاحتياطي والتجهيز">
                {bytes(state.backupDisk.availableForBackupBytes)}</Fact>
              <Fact label="آخر قياس">{at(state.backupDisk.measuredAtUtc)}</Fact>
            </dl> : <p className="operations-card__notice" role="alert">لا يمكن تأكيد المساحة المتاحة للنسخ
              قبل قياس قسم المستودع المحلي من المضيف.</p>}
          </div>
        </section>

        <section className="operations-card" aria-labelledby="restore-title">
          <header className="operations-card__header"><CardIcon kind="restore" />
            <div><p className="operations-card__eyebrow">التحقق من الاستعادة</p>
              <h2 id="restore-title">اختبار الاستعادة</h2></div></header>
          <StatusPill tone={restoreTone}>
            {restoreLabels[state.backup.restoreTestState] ?? "حالة الاختبار غير معروفة"}</StatusPill>
          <p className="operations-card__notice">هذا سجل تمرين الاستعادة الكامل. نتيجة زر الاستعادة المنعزلة تظهر في بطاقة النسخ الاحتياطي.</p>
          {state.backup.restoreTestState !== "PASSED" && <p className="operations-card__notice" role="alert">
            {state.backup.restoreTestState === "FAILED" ? "فشل آخر تمرين استعادة؛ يلزم التحقيق وإعادة التحقق."
              : "لم يُسجل تمرين استعادة كامل ناجح؛ قابلية الاستعادة لم تُؤهل بعد."}</p>}
          {state.backup.restoreVerificationOverdue && <p className="operations-card__notice" role="alert">
            تأخر موعد تمرين الاستعادة الكامل؛ نجاح النسخ لا يثبت إتمام هذا التمرين.</p>}
          {state.backup.restoreTestState === "PASSED" && restoreTone !== "positive"
            && !state.backup.restoreVerificationOverdue && <p className="operations-card__notice" role="alert">
              تفاصيل القياس أو موعد التمرين القادم غير مكتملة؛ لا يمكن تأكيد صلاحية نتيجة الاستعادة الحالية.</p>}
          <dl className="operations-facts">
            <Fact label="آخر اختبار">{state.backup.lastRestoreTestAtUtc
              ? at(state.backup.lastRestoreTestAtUtc) : "لا يوجد اختبار مسجل"}</Fact>
            {state.backup.lastRestoreTestDurationSeconds != null && <Fact label="المدة المقاسة">
              {Math.ceil(state.backup.lastRestoreTestDurationSeconds / 60)} دقيقة</Fact>}
            {state.backup.lastRestoreTestCutoffUtc && <Fact label="حد البيانات المستعادة">
              {at(state.backup.lastRestoreTestCutoffUtc)}</Fact>}
            {state.backup.lastRestoreTestOperator && <Fact label="المشغّل">
              {state.backup.lastRestoreTestOperator}</Fact>}
            {state.backup.nextRestoreTestAtUtc && state.backup.nextRestoreTestOwner &&
              <Fact label="التمرين القادم">{at(state.backup.nextRestoreTestAtUtc)}
                {" — "}{state.backup.nextRestoreTestOwner}</Fact>}
          </dl>
        </section>

        <section className="operations-card operations-card--wide" aria-labelledby="disk-title">
          <header className="operations-card__header"><CardIcon kind="disk" />
            <div><p className="operations-card__eyebrow">المساحة المتاحة</p>
              <h2 id="disk-title">سعة التخزين</h2></div></header>
          <div className="operations-card__statuses">
            <StatusPill tone={diskTone}>{diskLabels[state.disk.level]
              ?? "تعذر تحديد مستوى التخزين"}</StatusPill>
            <StatusPill tone={state.host.availability === "CURRENT" ? "positive"
              : state.host.availability === "UNAVAILABLE" || state.host.availability === "STALE"
                ? "warning" : "neutral"}>
              {hostLabels[state.host.availability] ?? "فحص المضيف غير معروف"}</StatusPill>
          </div>
          {state.disk.warningAr && <p className="operations-card__notice" role="alert">
            {state.disk.warningAr}</p>}
          {usedPercent !== null && <div className="operations-disk-meter">
            <div className="operations-disk-meter__labels"><span>{state.host.availability === "CURRENT"
              ? "المساحة المستخدمة في قياس المضيف" : "المساحة المستخدمة في وحدة الرفع"}</span>
              <strong>{Math.round(usedPercent)}٪</strong></div>
            <progress className={`operations-disk-meter__bar operations-disk-meter__bar--${diskTone}`}
              value={usedPercent} max={100} aria-label="نسبة المساحة المستخدمة" />
          </div>}
          <dl className="operations-facts operations-facts--columns">
            <Fact label={state.host.availability === "CURRENT" ? "سعة قرص المضيف المقاس"
              : "سعة وحدة ملفات الرفع"}>{measuredBytes(state.disk.totalBytes, state.disk.totalBytes)}</Fact>
            <Fact label="المساحة المتاحة في هذا القياس">{measuredBytes(state.disk.usableBytes, state.disk.totalBytes)}</Fact>
            <Fact label="سعة وحدة ملفات الرفع">{measuredBytes(state.disk.uploadTotalBytes, state.disk.uploadTotalBytes)}</Fact>
            <Fact label="المتاح لوحدة ملفات الرفع">{measuredBytes(state.disk.uploadUsableBytes, state.disk.uploadTotalBytes)}</Fact>
            <Fact label="احتياطي النظام المطلوب">{bytes(state.disk.hostReserveBytes)}</Fact>
            <Fact label="تقدير مساحة النسخ">{bytes(state.disk.backupForecastBytes)}</Fact>
            <Fact label="حجم قاعدة البيانات">{measuredBytes(state.disk.databaseBytes, state.disk.totalBytes)}</Fact>
            <Fact label="حجم الملفات المؤقتة">{measuredBytes(state.disk.stagedBytes, state.disk.totalBytes)}</Fact>
            <Fact label="حجم الملفات النهائية">{measuredBytes(state.disk.finalizedBytes, state.disk.totalBytes)}</Fact>
          </dl>
        </section>

        <section className="operations-card operations-card--wide" aria-labelledby="clock-title">
          <header className="operations-card__header"><CardIcon kind="clock" />
            <div><p className="operations-card__eyebrow">دقة الوقت</p>
              <h2 id="clock-title">الساعة</h2></div></header>
          <div className="operations-card__statuses">
            <StatusPill tone={clockTone}>{clockLabels[state.clock.anomalyCode]
              ?? "رُصد تغير غير معروف في الساعة"}</StatusPill>
            <StatusPill tone={state.host.availability !== "CURRENT" ? "warning"
              : state.host.clockState === "PASSED" ? "positive"
              : state.host.clockState === "NOT_CHECKED" ? "neutral" : "danger"}>
              {state.host.availability !== "CURRENT" ? "فحص ساعة المضيف غير متاح أو قديم"
                : operatorClockLabels[state.host.clockState] ?? "فحص الساعة غير معروف"}</StatusPill>
          </div>
          <dl className="operations-facts operations-facts--columns">
            {state.clock.anomalyObservedAtUtc && <Fact label="آخر رصد للمشكلة">
              {at(state.clock.anomalyObservedAtUtc)}</Fact>}
            {state.host.checkedAtUtc && <Fact label="آخر فحص محلي">
              {at(state.host.checkedAtUtc)}</Fact>}
          </dl>
        </section>
      </div>
    </>}
  </section>;
}
