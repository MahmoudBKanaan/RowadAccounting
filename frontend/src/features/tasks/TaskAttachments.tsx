import { useEffect, useState } from "react";
import { ApiError } from "../../shared/api/client";
import { attachmentDownloadPath, fetchAttachmentThumbnail,
  type TaskAttachmentView } from "./attachmentsApi";
import "./task-attachments.css";

function previewable(mime: string): boolean {
  return mime === "image/png" || mime === "image/jpeg";
}

function Attachment({ file, itemName }: { file: TaskAttachmentView; itemName?: string }) {
  const [preview, setPreview] = useState<string | null>(null);
  const [notice, setNotice] = useState("");

  useEffect(() => {
    setPreview(null); setNotice("");
    if (file.expired || !previewable(file.mimeClassification)) return;
    const controller = new AbortController();
    let url: string | null = null;
    void fetchAttachmentThumbnail(file.id, controller.signal).then((blob) => {
      if (controller.signal.aborted) return;
      url = URL.createObjectURL(blob);
      setPreview(url);
    }).catch((failure: unknown) => {
      if (controller.signal.aborted) return;
      setNotice(failure instanceof ApiError && failure.status === 404
        ? "لم يعد هذا المرفق متاحاً لحسابك." : "المعاينة غير متاحة؛ يمكنك تنزيل الملف.");
    });
    return () => { controller.abort(); if (url) URL.revokeObjectURL(url); };
  }, [file.id, file.mimeClassification, file.expired]);

  return <li className="task-attachment">
    <div className="task-attachment__preview">
      {preview ? <img src={preview} alt={`معاينة ${file.downloadName}`} />
        : <span aria-hidden="true">{file.mimeClassification === "application/pdf" ? "PDF" : "▣"}</span>}
    </div>
    <div className="task-attachment__details">
      {itemName && <strong className="task-attachment__line">{itemName}</strong>}
      <span className="task-attachment__kind">{file.kind === "DESIGN" ? "ملف تصميم" : "صورة نموذجية"}</span>
      <bdi dir="auto" className="task-attachment__name">{file.downloadName}</bdi>
      <small>{new Intl.NumberFormat("ar-SA").format(file.byteSize)} بايت</small>
      {file.expired ? <small role="status">انتهت صلاحية الملف بعد ٢٥ يوماً من الرفع.</small>
        : file.expiresAt && <small>متاح حتى {new Intl.DateTimeFormat("ar-SA", {
          dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Riyadh",
        }).format(new Date(file.expiresAt))}</small>}
      {notice && <small role="status">{notice}</small>}
    </div>
    {!file.expired && <a href={attachmentDownloadPath(file.id)}>تنزيل الملف</a>}
  </li>;
}

/** Render only attachment metadata supplied by the authorized task-detail API. */
export function TaskAttachments({ attachments, items }: { attachments: TaskAttachmentView[];
  items?: { orderLineId: string; nameAr: string }[] }) {
  return <section className="task-detail__card task-detail__attachments"
    aria-labelledby="task-attachments-title">
    <div className="task-detail__card-heading">
      <span className="task-detail__card-mark task-detail__card-mark--green" aria-hidden="true">▣</span>
      <div><h2 id="task-attachments-title">المرفقات</h2>
        <p>تُحذف ملفات التصميم والصور تلقائياً بعد ٢٥ يوماً من الرفع.</p></div>
    </div>
    {attachments.length ? <ul className="task-attachments">
      {[...attachments].sort((a, b) => a.position - b.position)
        .map((file) => <Attachment key={file.id} file={file}
          itemName={file.orderLineId ? items?.find((item) =>
            item.orderLineId === file.orderLineId)?.nameAr ?? "بند الطلب" : undefined} />)}
    </ul> : <p className="task-detail__empty">لا توجد مرفقات متاحة.</p>}
  </section>;
}
