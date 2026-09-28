import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { PdfView } from "../../shared/documents/PdfView";
import { getDocumentRenderStatus, retryDocumentRender } from "./ordersApi";

/** Progress and printing for one existing document; never calls issuance/payment. */
export function DocumentRenderStatus({ kind, documentId, writable, documentLabel }:
  { kind: "invoices" | "receipts"; documentId: string; writable: boolean;
    documentLabel?: string }) {
  const invoice = kind === "invoices";
  const label = documentLabel ?? (invoice ? "الفاتورة" : "الفاتورة الضريبية");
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

  const current = status.data;
  return <section className="order-detail__document" aria-label={`حالة ملف ${label}`} aria-live="polite">
    <div className="order-detail__action-heading">
      <span className="order-detail__action-icon order-detail__action-icon--green" aria-hidden="true">▣</span>
      <div><h2>ملف {label}</h2><p>حالة التجهيز والطباعة</p></div>
    </div>
    {status.isPending ? <p role="status">جارٍ التحقق من تجهيز ملف {label}…</p>
      : status.isError ? <>
          <p role="alert">تعذر عرض حالة ملف {label}.</p>
          <div className="order-detail__document-actions">
            <button type="button" onClick={() => { void status.refetch(); }}>تحديث الحالة</button>
          </div>
        </>
        : current && <>
          {current.renderState === "READY" && <p>ملف {label} جاهز للطباعة.</p>}
          {current.renderState === "PENDING" && <p>جارٍ تجهيز ملف {label}.</p>}
          {current.renderState === "FAILED" && <p role="alert">{current.message} فشل تجهيز ملف الطباعة لا يلغي إصدار المستند أو تأكيد السداد المسجل. تحقق من حالة الطلب قبل أي إجراء جديد.</p>}
          {current.jobState === "RETRY" && current.nextAttemptAt && <p>
            ستجري إعادة المحاولة تلقائياً بعد {formatRiyadhDateTime(current.nextAttemptAt)}.
          </p>}
          {retryError && <p role="alert">{retryError}</p>}
          <div className="order-detail__document-actions">
            {current.renderState === "READY" && <PdfView kind={kind} documentId={documentId}
              label={label} />}
            {current.canRetry && <button type="button" disabled={!writable || busy}
              onClick={() => { void retry(); }}>
              {busy ? "جارٍ طلب إعادة التجهيز…" : `إعادة تجهيز ملف ${label}`}
            </button>}
            <button type="button" onClick={() => { void status.refetch(); }}>تحديث حالة الملف</button>
          </div>
        </>}
  </section>;
}
