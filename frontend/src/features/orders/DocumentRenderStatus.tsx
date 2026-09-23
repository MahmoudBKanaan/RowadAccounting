import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { PdfView } from "../../shared/documents/PdfView";
import { getDocumentRenderStatus, retryDocumentRender } from "./ordersApi";

/** Progress and printing for one existing document; never calls issuance/payment. */
export function DocumentRenderStatus({ kind, documentId, writable }:
  { kind: "invoices" | "receipts"; documentId: string; writable: boolean }) {
  const invoice = kind === "invoices";
  const label = invoice ? "الفاتورة" : "سند القبض";
  const status = useQuery({ queryKey: ["document-render", kind, documentId],
    queryFn: ({ signal }) => getDocumentRenderStatus(kind, documentId, signal),
    retry: false,
    refetchInterval: (query) => query.state.data?.renderState === "READY" ? false : 5000 });
  const [busy, setBusy] = useState(false);
  const [retryError, setRetryError] = useState("");

  async function retry() {
    if (busy || !writable || !status.data?.canRetry) return;
    setBusy(true); setRetryError("");
    try {
      await retryDocumentRender(kind, documentId);
      await status.refetch();
    } catch (failure) {
      // A lost response does not prove failure; the same-job status is authority.
      setRetryError(failure instanceof ApiError && failure.status === 409
        ? "تغيرت حالة تجهيز الملف. حدّث الحالة قبل إعادة المحاولة."
        : "لم يتأكد إرسال طلب إعادة التجهيز. تحقق من حالته قبل المحاولة مجدداً.");
      await status.refetch();
    } finally { setBusy(false); }
  }

  if (status.isPending) return <p role="status">جارٍ التحقق من تجهيز ملف {label}…</p>;
  if (status.isError) return <p role="alert">
    تعذر عرض حالة ملف {label}. <button type="button"
      onClick={() => { void status.refetch(); }}>تحديث الحالة</button>
  </p>;

  const current = status.data;
  return <section aria-label={`حالة ملف ${label}`} aria-live="polite">
    {current.renderState === "READY" && <p>ملف {label} جاهز للطباعة.</p>}
    {current.renderState === "READY" && <PdfView kind={kind} documentId={documentId} />}
    {current.renderState === "PENDING" && <p>جارٍ تجهيز ملف {label}.</p>}
    {current.renderState === "FAILED" && <p role="alert">{current.message} فشل تجهيز ملف الطباعة لا يلغي إصدار المستند أو تأكيد السداد المسجل. تحقق من حالة الطلب قبل أي إجراء جديد.</p>}
    {current.jobState === "RETRY" && current.nextAttemptAt && <p>
      ستجري إعادة المحاولة تلقائياً بعد {formatRiyadhDateTime(current.nextAttemptAt)}.
    </p>}
    {current.canRetry && <button type="button" disabled={!writable || busy}
      onClick={() => { void retry(); }}>
      {busy ? "جارٍ طلب إعادة التجهيز…" : `إعادة تجهيز ملف ${label}`}
    </button>}
    {retryError && <p role="alert">{retryError}</p>}
    <button type="button" onClick={() => { void status.refetch(); }}>تحديث حالة الملف</button>
  </section>;
}
