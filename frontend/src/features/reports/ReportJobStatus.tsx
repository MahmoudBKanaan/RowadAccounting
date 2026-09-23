import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { downloadReportJob, getReportJob } from "./reportJobsApi";

export type ExportContext = {
  reportLabel: string;
  dateBasisLabel: string;
  filters: Record<string, string>;
  asOf: string;
  rowCount: number;
};

const stateLabels = {
  PENDING: "في قائمة الانتظار", RUNNING: "جارٍ تجهيز التقرير",
  RETRY: "ستعاد محاولة التجهيز", READY: "اكتمل تجهيز التقرير",
  FAILED: "تعذر تجهيز التقرير", EXPIRED: "انتهت صلاحية ملف التقرير",
} as const;

export function ReportJobStatus({ id, accountId, context, onStateChange }: {
  id: string; accountId: string; context: ExportContext;
  onStateChange: (state: string) => void;
}) {
  const [downloadError, setDownloadError] = useState("");
  const [downloading, setDownloading] = useState(false);
  const downloadController = useRef<AbortController | null>(null);
  const query = useQuery({ queryKey: ["report-job", accountId, id],
    queryFn: ({ signal }) => getReportJob(id, signal), retry: false,
    refetchInterval: (current) => current.state.status === "error" ? false
      : current.state.data?.state === "EXPIRED" || current.state.data?.state === "FAILED"
        ? false : current.state.data?.state === "READY" ? 60_000 : 2_000 });

  useEffect(() => () => { downloadController.current?.abort(); }, []);
  useEffect(() => {
    if (query.data) onStateChange(query.data.state);
  }, [query.data, onStateChange]);

  async function download() {
    if (downloading) return;
    setDownloading(true);
    setDownloadError("");
    const controller = new AbortController();
    downloadController.current = controller;
    try {
      const latest = await query.refetch();
      if (latest.isError || latest.data?.state !== "READY" || !latest.data.downloadUrl) {
        setDownloadError("لم يعد الملف متاحاً. تحقق من حالة الطلب وأنشئ تصديراً جديداً عند انتهاء صلاحيته.");
        return;
      }
      const blob = await downloadReportJob(id, controller.signal);
      if (controller.signal.aborted) return;
      const extension = blob.type === "application/pdf" ? "pdf"
        : blob.type === "application/zip" ? "zip" : null;
      if (!extension) throw new Error("نوع ملف التقرير غير متوقع.");
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = `report-${id}.${extension}`;
      document.body.append(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
    } catch (error) {
      if (controller.signal.aborted) return;
      if (error instanceof ApiError && error.status === 404) {
        setDownloadError("انتهت صلاحية ملف التقرير أو لم يعد متاحاً. أنشئ طلب تصدير جديداً.");
        void query.refetch();
      } else if (error instanceof ApiError && [401, 403].includes(error.status)) {
        setDownloadError("لم تعد لديك صلاحية تنزيل هذا التقرير.");
      } else setDownloadError(error instanceof Error ? error.message : "تعذر تنزيل التقرير.");
    } finally {
      downloadController.current = null;
      setDownloading(false);
    }
  }

  const job = query.isError ? null : query.data;
  return <section className="report-job-status" aria-label="حالة تصدير التقرير">
    <h2>طلب تصدير {context.reportLabel}</h2>
    <p>أساس التاريخ: {context.dateBasisLabel}. السجلات: {context.rowCount}.</p>
    <dl>{Object.entries(context.filters).map(([label, value]) =>
      <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
    <p>وقت تثبيت البيانات: {formatRiyadhDateTime(context.asOf)}</p>
    {query.isPending && <p role="status">جارٍ جلب حالة التصدير…</p>}
    {query.isError && <div role="alert">تعذر جلب حالة التصدير أو تغيرت صلاحيتك.
      <button type="button" onClick={() => void query.refetch()}>إعادة التحقق</button></div>}
    {job && <>
      <p role="status">{stateLabels[job.state]}{["PENDING", "RUNNING", "RETRY"].includes(job.state)
        ? ` — ${job.progressPct}%` : ""}</p>
      {job.completedAt && <p>وقت اكتمال التجهيز: {formatRiyadhDateTime(job.completedAt)}</p>}
      {job.state === "READY" && <>
        <p>الأجزاء: {job.partCount}. صلاحية الملف حتى: {job.expiresAt
          ? formatRiyadhDateTime(job.expiresAt) : "—"}.</p>
        <button type="button" disabled={downloading} onClick={() => void download()}>
          {downloading ? "جارٍ التنزيل…" : "تنزيل التقرير"}</button>
      </>}
      {job.state === "FAILED" && <p role="alert">فشل تجهيز الملف بعد المحاولات المتاحة. أنشئ طلب تصدير جديداً.</p>}
      {job.state === "EXPIRED" && <p role="alert">انتهت صلاحية الملف. أنشئ طلب تصدير جديداً لعوامل التصفية المطلوبة.</p>}
    </>}
    {downloadError && <p role="alert">{downloadError}</p>}
  </section>;
}
