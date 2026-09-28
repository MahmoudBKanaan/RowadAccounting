import { useEffect, useRef, useState, type ChangeEvent, type Dispatch, type SetStateAction } from "react";
import { useQuery } from "@tanstack/react-query";
import { AttachmentList } from "./AttachmentList";
import { cancelTaskUpload, getUploadCapacity, MAX_TASK_FILE_BYTES, stageTaskFile,
  TASK_FILE_SIZE_ERROR_AR, taskError,
  type AttachmentKind, type DraftFile, type UploadCapacity } from "../../features/tasks/taskFiles";
import "./uploads.css";

type Props = { files: DraftFile[]; onChange: Dispatch<SetStateAction<DraftFile[]>>;
  disabled: boolean; totalFiles?: number; itemName?: string; allowNewFiles?: boolean };

export function UploadField({ files, onChange, disabled, totalFiles, itemName,
    allowNewFiles = true }: Props) {
  const [kind, setKind] = useState<AttachmentKind>("DESIGN");
  const [notice, setNotice] = useState("");
  const [removing, setRemoving] = useState<string | null>(null);
  const capacityQuery = useQuery({ queryKey: ["upload-capacity"],
    queryFn: getUploadCapacity, retry: false, staleTime: 5_000 });
  const capacity: UploadCapacity | null = capacityQuery.isError
    ? { level: "BLOCKED", messageAr: "تعذر التحقق من سعة التخزين أو الاتصال بالخادم المحلي." }
    : capacityQuery.data ?? null;
  const controllers = useRef(new Map<string, AbortController>());
  useEffect(() => () => { controllers.current.forEach((controller) => controller.abort()); }, []);
  const uploading = files.some((file) => file.state === "uploading");
  const intakeBlocked = capacity?.level === "BLOCKED";

  async function start(item: DraftFile) {
    if (!item.file) return;
    const controller = new AbortController();
    controllers.current.set(item.localId, controller);
    onChange((old) => old.map((file) => file.localId === item.localId
      ? { ...file, state: "uploading", progress: 0, error: undefined } : file));
    try {
      const result = await stageTaskFile(item.file, (sent, total) => {
        onChange((old) => old.map((file) => file.localId === item.localId
          ? { ...file, progress: Math.min(100, Math.floor(sent * 100 / total)) } : file));
      }, controller.signal);
      if (result.status !== "STAGED" || !result.uploadId) {
        throw new Error("لم يؤكد الخادم اكتمال الرفع المؤقت.");
      }
      onChange((old) => old.map((file) => file.localId === item.localId
        ? { ...file, state: "staged", progress: 100, uploadId: result.uploadId,
          byteSize: result.byteSize, file: undefined } : file));
    } catch (failure) {
      if (controller.signal.aborted) return;
      onChange((old) => old.map((file) => file.localId === item.localId
        ? { ...file, state: "error", error: taskError(failure) } : file));
    } finally { controllers.current.delete(item.localId); }
    void capacityQuery.refetch();
  }

  function pick(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file || disabled || !allowNewFiles || intakeBlocked) return;
    if ((totalFiles ?? files.length) >= 10) {
      setNotice("الحد الأقصى عشرة مرفقات للمهمة."); return;
    }
    if (file.size < 1 || file.size > MAX_TASK_FILE_BYTES) {
      setNotice(TASK_FILE_SIZE_ERROR_AR); return;
    }
    setNotice("");
    const item: DraftFile = { localId: crypto.randomUUID(), kind, name: file.name,
      byteSize: file.size, mimeClassification: file.type || "application/octet-stream",
      state: "uploading", progress: 0, file };
    onChange((old) => [...old, item]);
    void start(item);
  }

  async function cancel(item: DraftFile) {
    setNotice("");
    if (item.state === "uploading") {
      controllers.current.get(item.localId)?.abort();
      onChange((old) => old.filter((file) => file.localId !== item.localId));
      setNotice("أُلغي الإرسال من المتصفح؛ إن وصل الملف إلى الخادم فستنتهي نسخته المؤقتة تلقائياً.");
      return;
    }
    if (item.uploadId) {
      setRemoving(item.localId);
      try { await cancelTaskUpload(item.uploadId); }
      catch (failure) { setNotice(taskError(failure)); setRemoving(null); return; }
      setRemoving(null);
    }
    onChange((old) => old.filter((file) => file.localId !== item.localId));
  }

  const title = itemName ? `ملفات البند: ${itemName}` : "ملفات المهمة";
  return <fieldset className="upload-field" disabled={disabled || removing !== null}>
    <legend className="upload-field__legend">{title}</legend>
    <h3 className="upload-field__title" aria-hidden="true">{title}</h3>
    <p>{itemName
      ? "ملفات هذا البند اختيارية؛ يجب أن تحتوي المهمة على ملف تصميم واحد على الأقل، وبحد أقصى عشرة ملفات للمهمة و٢٠ ميجابايت لكل ملف."
      : "ملف تصميم واحد على الأقل، حتى عشرة ملفات، وحد كل ملف ٢٠ ميجابايت."}</p>
    {capacity === null && <p role="status">جارٍ التحقق من سعة التخزين…</p>}
    {capacity?.messageAr && <p role="status">{capacity.messageAr}</p>}
    {allowNewFiles && <label>تصنيف الملف الجديد <select value={kind}
      onChange={(event) => setKind(event.target.value as AttachmentKind)}>
      <option value="DESIGN">ملف تصميم</option><option value="MOCKUP">صورة نموذجية</option>
    </select></label>}
    {allowNewFiles && <label>اختيار ملف واحد <input type="file" onChange={pick}
      disabled={disabled || uploading || (totalFiles ?? files.length) >= 10 || intakeBlocked} /></label>}
    {notice && <p role="status">{notice}</p>}
    <AttachmentList files={files} disabled={disabled} onChange={onChange}
      onCancel={(file) => { void cancel(file); }} onRetry={(file) => { void start(file); }} />
  </fieldset>;
}
