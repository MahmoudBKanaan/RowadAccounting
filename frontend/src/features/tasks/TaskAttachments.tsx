import { useEffect, useState } from "react";
import { ApiError } from "../../shared/api/client";
import { attachmentDownloadPath, fetchAttachmentThumbnail,
  type TaskAttachmentView } from "./attachmentsApi";
import "./task-attachments.css";

function previewable(mime: string): boolean {
  return mime === "image/png" || mime === "image/jpeg";
}

function Attachment({ file }: { file: TaskAttachmentView }) {
  const [preview, setPreview] = useState<string | null>(null);
  const [notice, setNotice] = useState("");

  useEffect(() => {
    setPreview(null); setNotice("");
    if (!previewable(file.mimeClassification)) return;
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
  }, [file.id, file.mimeClassification]);

  return <li className="task-attachment">
    <div className="task-attachment__preview">
      {preview ? <img src={preview} alt={`معاينة ${file.originalName}`} />
        : <span aria-hidden="true">{file.mimeClassification === "application/pdf" ? "PDF" : "▣"}</span>}
    </div>
    <div className="task-attachment__details">
      <span className="task-attachment__kind">{file.kind === "DESIGN" ? "ملف تصميم" : "صورة نموذجية"}</span>
      <bdi dir="auto" className="task-attachment__name">{file.originalName}</bdi>
      <small>{new Intl.NumberFormat("ar-SA").format(file.byteSize)} بايت</small>
      {notice && <small role="status">{notice}</small>}
    </div>
    <a href={attachmentDownloadPath(file.id)}>تنزيل الملف</a>
  </li>;
}

/** Render only attachment metadata supplied by the authorized task-detail API. */
export function TaskAttachments({ attachments }: { attachments: TaskAttachmentView[] }) {
  if (attachments.length === 0) return <p>لا توجد مرفقات متاحة.</p>;
  return <section aria-labelledby="task-attachments-title">
    <h2 id="task-attachments-title">المرفقات</h2>
    <ul className="task-attachments">
      {[...attachments].sort((a, b) => a.position - b.position)
        .map((file) => <Attachment key={file.id} file={file} />)}
    </ul>
  </section>;
}
