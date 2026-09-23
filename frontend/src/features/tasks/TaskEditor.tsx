import { useEffect, useRef, useState, type FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useParams } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { ApiError, apiRequest } from "../../shared/api/client";
import { CommandIntent, uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { UploadField } from "../../shared/uploads/UploadField";
import type { TaskAttachmentView } from "./attachmentsApi";
import { getTaskOptions, retainedFiles, taskDraft, taskError, updateTask,
  type DraftFile, type SavedTask, type TaskOption } from "./taskFiles";

type EditDetail = { id: string; displayNumber: string; createdBy: string;
  title: string; description: string | null; conditions: string | null;
  status: "CREATED" | "IN_PROGRESS" | "COMPLETED" | "FAILED";
  version: number; applicationOptions: { code: string; label: string }[];
  attachments: TaskAttachmentView[] };

export function TaskEditor() {
  const { id } = useParams();
  const editing = Boolean(id);
  const { me } = useSession();
  const connection = useConnectionState();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const saved = useQuery({ queryKey: ["task-detail", id], enabled: editing, retry: false,
    queryFn: ({ signal }) => apiRequest<EditDetail>(
      `/api/v1/tasks/${encodeURIComponent(id!)}`, { signal, activity: "background" }) });
  const availableOptions = useQuery({ queryKey: ["task-options"], retry: false,
    queryFn: ({ signal }) => getTaskOptions(signal) });
  const [loadedId, setLoadedId] = useState<string | null>(null);
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [conditions, setConditions] = useState("");
  const [options, setOptions] = useState<string[]>([]);
  const [files, setFiles] = useState<DraftFile[]>([]);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [uncertainEdit, setUncertainEdit] = useState(false);
  const [conflict, setConflict] = useState(false);
  const command = useRef<CommandIntent<SavedTask> | null>(null);

  useEffect(() => {
    if (!id || !saved.data || loadedId === id) return;
    setTitle(saved.data.title); setDescription(saved.data.description ?? "");
    setConditions(saved.data.conditions ?? "");
    setOptions(saved.data.applicationOptions.map((option) => option.code));
    setFiles(retainedFiles(saved.data.attachments)); setLoadedId(id);
  }, [id, saved.data, loadedId]);

  const detail = editing ? saved.data : undefined;
  const eligible = !editing || Boolean(detail && detail.status === "CREATED"
    && detail.createdBy === me?.id && me.permissions.includes("tasks.update.own"));
  const uncertainCreate = command.current?.state.kind === "uncertain";
  const locked = busy || !eligible || uncertainCreate || uncertainEdit || conflict;
  const savedLabels = new Map(saved.data?.applicationOptions.map((item) =>
    [item.code, item.label] as const) ?? []);
  const selectableOptions: TaskOption[] = (availableOptions.data ?? []).map((item) => ({
    code: item.code, label: savedLabels.get(item.code) ?? item.label,
  }));
  for (const item of saved.data?.applicationOptions ?? []) {
    if (!selectableOptions.some((option) => option.code === item.code)) {
      selectableOptions.push(item);
    }
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (locked || connection !== "online") return;
    setError("");
    let request;
    try { request = taskDraft(title, description, conditions, options, files); }
    catch (failure) { setError(taskError(failure)); return; }
    setBusy(true);
    try {
      if (detail) {
        const result = await updateTask(detail.id, detail.version, request);
        await cache.invalidateQueries({ queryKey: ["task-detail", detail.id] });
        void navigate(`/tasks/${result.id}`);
      } else {
        command.current = new CommandIntent<SavedTask>({ path: "/api/v1/tasks",
          method: "POST", operation: "tasks.create", body: request });
        await submitCreate(false);
      }
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 409) setConflict(true);
      if (detail && uncertainMutationFailure(failure)) setUncertainEdit(true);
      setError(taskError(failure));
    } finally { setBusy(false); }
  }

  async function submitCreate(reconcile: boolean) {
    const current = command.current;
    if (!current) return;
    const result = reconcile ? await current.reconcile() : await current.submit();
    if (result.kind === "confirmed") {
      void navigate(`/tasks/${result.result.id}`);
    } else {
      setError("message" in result ? result.message : "الحفظ جارٍ؛ انتظر نتيجة الخادم.");
      if (result.kind === "conflict") setConflict(true);
      if (result.kind === "rejected") command.current = null;
    }
  }

  if (editing && saved.isPending) return <p role="status">جارٍ تحميل المهمة…</p>;
  if (editing && saved.isError) return <section role="alert">
    <h1>تعذر فتح المهمة</h1><p>{taskError(saved.error)}</p>
    <Link to={`/tasks/${encodeURIComponent(id!)}`}>عودة إلى تفاصيل المهمة</Link>
  </section>;

  return <section aria-labelledby="task-editor-title">
    <p><Link to={detail ? `/tasks/${detail.id}` : "/tasks"}>العودة إلى المهام</Link></p>
    <h1 id="task-editor-title">{editing ? "تعديل المهمة" : "إنشاء مهمة"}</h1>
    {!eligible && <p role="status">هذه المهمة مقفلة أو لا تملك حق تعديلها. المرفقات للقراءة فقط.</p>}
    <p>الملفات المرفوعة هنا مؤقتة. لا تُحدّث تعليمات الإنتاج إلا بعد تأكيد حفظ المهمة.</p>
    <form onSubmit={(event) => { void save(event); }}>
      <label>عنوان المهمة <input required maxLength={200} value={title} disabled={locked}
        onChange={(event) => setTitle(event.target.value)} /></label>
      <label>الوصف (اختياري) <textarea maxLength={5000} value={description} disabled={locked}
        onChange={(event) => setDescription(event.target.value)} /></label>
      <label>شروط التنفيذ (اختياري) <textarea maxLength={2000} value={conditions} disabled={locked}
        onChange={(event) => setConditions(event.target.value)} /></label>
      <fieldset disabled={locked}>
        <legend>خيارات التطبيق (اختياري، يمكن اختيار أكثر من خيار)</legend>
        {availableOptions.isPending && <p role="status">جارٍ تحميل خيارات التطبيق…</p>}
        {availableOptions.isError && <p role="alert">
          تعذر تحميل الخيارات المتاحة. الخيارات المحفوظة لا تزال ظاهرة؛ حدّث الصفحة للمحاولة مجدداً.
        </p>}
        {selectableOptions.map((item) => <label key={item.code}>
          <input type="checkbox" checked={options.includes(item.code)}
            onChange={(event) => setOptions((current) => event.target.checked
              ? [...current, item.code] : current.filter((code) => code !== item.code))} />
          {item.label}{!availableOptions.data?.some((current) => current.code === item.code)
            && <span> (خيار محفوظ لم يعد متاحاً للمهام الجديدة)</span>}
        </label>)}
      </fieldset>
      <UploadField files={files} onChange={setFiles} disabled={locked || connection !== "online"} />
      {error && <p role="alert">{error}</p>}
      {conflict && detail && <Link to={`/tasks/${detail.id}`}>
        حدث تعارض في حالة المهمة أو نسختها؛ افتح التفاصيل المحدّثة قبل إعادة المحاولة.
      </Link>}
      {uncertainEdit && detail && <p role="status">
        نتيجة التعديل غير مؤكدة. افتح المهمة وتحقق من النسخة والمرفقات قبل إعادة الإرسال.
      </p>}
      {uncertainCreate && <button type="button" disabled={busy || connection !== "online"}
        onClick={() => { void submitCreate(true); }}>التحقق من نتيجة الحفظ بالمفتاح نفسه</button>}
      <button type="submit" disabled={locked || connection !== "online"}>
        {busy ? "جارٍ الحفظ…" : editing ? "حفظ تعديل المهمة" : "حفظ المهمة وربط الملفات"}
      </button>
    </form>
  </section>;
}
