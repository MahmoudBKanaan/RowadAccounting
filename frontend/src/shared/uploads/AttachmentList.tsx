import type { Dispatch, SetStateAction } from "react";
import type { DraftFile } from "../../features/tasks/taskFiles";
import { attachmentDownloadPath } from "../../features/tasks/attachmentsApi";

type Props = { files: DraftFile[]; disabled: boolean;
  onChange: Dispatch<SetStateAction<DraftFile[]>>;
  onCancel: (file: DraftFile) => void; onRetry: (file: DraftFile) => void };

/** Staged files are visibly temporary; only retained files get protected download links. */
export function AttachmentList({ files, disabled, onChange, onCancel, onRetry }: Props) {
  if (files.length === 0) return <p>لم تُضف ملفات بعد. يلزم ملف تصميم واحد على الأقل.</p>;
  return <ul className="upload-list">{files.map((file) => <li key={file.localId}>
    <span aria-hidden="true" className="upload-list__icon">
      {file.mimeClassification === "application/pdf" ? "PDF" : "▣"}
    </span>
    <div className="upload-list__details">
      <bdi dir="auto">{file.name}</bdi>
      <small>{new Intl.NumberFormat("ar-SA").format(file.byteSize)} بايت</small>
      <label>تصنيف المرفق <select value={file.kind} disabled={disabled}
        onChange={(event) => onChange((old) => old.map((item) => item.localId === file.localId
          ? { ...item, kind: event.target.value as DraftFile["kind"] } : item))}>
        <option value="DESIGN">ملف تصميم</option><option value="MOCKUP">صورة نموذجية</option>
      </select></label>
      {file.state === "uploading" && <>
        <progress max="100" value={file.progress} aria-label={`تقدم رفع ${file.name}`} />
        <small>أُرسلت {file.progress}٪ من البايتات؛ التحقق لم يكتمل بعد.</small>
      </>}
      {file.state === "staged" && <small role="status">
        رُفع مؤقتاً فقط. لن يصبح مرفق مهمة حتى ينجح حفظ المهمة.
      </small>}
      {file.state === "retained" && <small>{file.expired
        ? "انتهت صلاحية المرفق بعد ٢٥ يوماً. أزله وأرفق نسخة جديدة."
        : "مرفق محفوظ؛ يُحذف تلقائياً بعد ٢٥ يوماً من الرفع."}</small>}
      {file.state === "error" && <small role="alert">{file.error}</small>}
    </div>
    <div className="upload-list__actions">
      {file.state === "retained" && !file.expired && file.retainedFileId &&
        <a href={attachmentDownloadPath(file.retainedFileId)}>تنزيل النسخة المحمية</a>}
      {file.state === "error" && !disabled && <button type="button"
        onClick={() => onRetry(file)}>إعادة الرفع</button>}
      {!disabled && <button type="button" onClick={() => onCancel(file)}>
        {file.state === "uploading" ? "إلغاء الرفع" : "إزالة"}</button>}
    </div>
  </li>)}</ul>;
}
