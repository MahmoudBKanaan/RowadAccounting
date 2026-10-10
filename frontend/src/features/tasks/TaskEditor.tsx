import { useEffect, useRef, useState, type Dispatch, type FormEvent, type SetStateAction } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useParams, useSearchParams } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { ApiError, apiRequest } from "../../shared/api/client";
import { CommandIntent, uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { SarAmount } from "../../shared/format/identifiers";
import { UploadField } from "../../shared/uploads/UploadField";
import type { TaskAttachmentView } from "./attachmentsApi";
import { cancelTaskUpload, getEligibleOrders, getOrderItems, getTaskOptions, retainedFiles, taskDraft,
  taskError, updateTask, type DraftFile, type SavedTask, type TaskOption,
  type EligibleOrder, type TaskOrderItem } from "./taskFiles";
import "./tasks.css";

type EditDetail = { id: string; displayNumber: string; createdBy: string;
  title: string; description: string | null; conditions: string | null;
  status: "CREATED" | "IN_PROGRESS" | "COMPLETED" | "FAILED";
  version: number; applicationOptions: { code: string; label: string }[];
  lineOptions: { orderLineId: string; code: string; label: string }[];
  attachments: TaskAttachmentView[]; orderId: string | null;
  orderNumber: string | null; items: TaskOrderItem[]; deliveryHours: number | null };

export function TaskEditor() {
  const { id } = useParams();
  const [searchParams] = useSearchParams();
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
  const [orderId, setOrderId] = useState<string | null>(
    editing ? null : searchParams.get("orderId"));
  const [orderLineIds, setOrderLineIds] = useState<string[]>([]);
  const eligibleOrders = useQuery({ queryKey: ["task-eligible-orders"],
    enabled: !editing, retry: false,
    queryFn: ({ signal }) => getEligibleOrders("", signal) });
  const availableItems = useQuery({ queryKey: ["task-order-items", orderId],
    enabled: !editing && Boolean(orderId) && eligibleOrders.data?.some(
      (order) => order.id === orderId) === true, retry: false,
    queryFn: ({ signal }) => getOrderItems(orderId!, signal) });
  const [loadedId, setLoadedId] = useState<string | null>(null);
  const [loadedDetail, setLoadedDetail] = useState<EditDetail | null>(null);
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [conditions, setConditions] = useState("");
  const [deliveryHours, setDeliveryHours] = useState("");
  const [options, setOptions] = useState<string[]>([]);
  const [files, setFiles] = useState<DraftFile[]>([]);
  const [lineOptions, setLineOptions] = useState<Record<string, string[]>>({});
  const [lineFiles, setLineFiles] = useState<Record<string, DraftFile[]>>({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [uncertainEdit, setUncertainEdit] = useState(false);
  const [conflict, setConflict] = useState(false);
  const command = useRef<CommandIntent<SavedTask> | null>(null);

  function loadSnapshot(value: EditDetail) {
    // Fields, attachments and submission version advance only together.
    setLoadedDetail(value);
    setTitle(value.title); setDescription(value.description ?? "");
    setConditions(value.conditions ?? "");
    setDeliveryHours(value.deliveryHours?.toString() ?? "");
    setOptions(value.applicationOptions.map((option) => option.code));
    setOrderId(value.orderId);
    setOrderLineIds(value.items.map((item) => item.orderLineId));
    setFiles(retainedFiles(value.attachments.filter((file) => !file.orderLineId)));
    setLineFiles(Object.fromEntries(value.items.map((item) => [item.orderLineId,
      retainedFiles(value.attachments.filter((file) =>
        file.orderLineId === item.orderLineId))])));
    setLineOptions(Object.fromEntries(value.items.map((item) => [item.orderLineId,
      (value.lineOptions ?? []).filter((option) =>
        option.orderLineId === item.orderLineId).map((option) => option.code)])));
  }
  useEffect(() => {
    if (!id || !saved.data || loadedId === id) return;
    loadSnapshot(saved.data); setLoadedId(id);
  }, [id, saved.data, loadedId]);

  const detail = editing && loadedId === id ? loadedDetail ?? undefined : undefined;
  const latest = editing ? saved.data : undefined;
  const stale = Boolean(detail && latest && String(detail.version) !== String(latest.version));
  const eligible = !editing || Boolean(latest && latest.status === "CREATED"
    && latest.createdBy === me?.id && me.permissions.includes("tasks.update.own"));
  const uncertainCreate = command.current?.state.kind === "uncertain";
  const locked = busy || !eligible || uncertainCreate || uncertainEdit || conflict || stale;
  const savedLabels = new Map(detail?.applicationOptions.map((item) =>
    [item.code, item.label] as const) ?? []);
  const selectableOptions: TaskOption[] = (availableOptions.data ?? []).map((item) => ({
    code: item.code, label: savedLabels.get(item.code) ?? item.label,
  }));
  for (const item of detail?.applicationOptions ?? []) {
    if (!selectableOptions.some((option) => option.code === item.code)) {
      selectableOptions.push(item);
    }
  }
  for (const item of detail?.lineOptions ?? []) {
    if (!selectableOptions.some((option) => option.code === item.code)) {
      selectableOptions.push({ code: item.code, label: item.label });
    }
  }
  const orderItems = editing ? detail?.items ?? [] : availableItems.data ?? [];
  const orderChoices: EligibleOrder[] = eligibleOrders.data ?? [];
  const unavailableOrder = !editing && Boolean(orderId) && eligibleOrders.isSuccess
    && !orderChoices.some((order) => order.id === orderId);
  const selectedItems = orderItems.filter((item) => orderLineIds.includes(item.orderLineId));
  const totalFiles = files.length + selectedItems.reduce((count, item) =>
    count + (lineFiles[item.orderLineId]?.length ?? 0), 0);
  const changeLineFiles = (lineId: string): Dispatch<SetStateAction<DraftFile[]>> => (action) =>
    setLineFiles((current) => ({ ...current, [lineId]: typeof action === "function"
      ? action(current[lineId] ?? []) : action }));
  function discardLineFiles(lineIds: string[]) {
    for (const lineId of lineIds) {
      for (const file of lineFiles[lineId] ?? []) {
        if (file.uploadId) void cancelTaskUpload(file.uploadId).catch(() => undefined);
      }
    }
    setLineFiles((current) => Object.fromEntries(Object.entries(current)
      .filter(([lineId]) => !lineIds.includes(lineId))));
    setLineOptions((current) => Object.fromEntries(Object.entries(current)
      .filter(([lineId]) => !lineIds.includes(lineId))));
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (locked || connection !== "online" || editing && saved.isError) return;
    setError("");
    if (unavailableOrder) {
      setError("الطلب غير متاح للمهمة. اختر طلباً مسدداً جزئياً أو بالكامل وله بنود متاحة.");
      return;
    }
    let request;
    try { request = taskDraft(title, description, conditions, options,
      [...files, ...selectedItems.flatMap((item) => (lineFiles[item.orderLineId] ?? [])
        .map((file) => ({ ...file, orderLineId: item.orderLineId })))],
      orderId, orderLineIds, !editing, deliveryHours,
      selectedItems.map((item) => ({ orderLineId: item.orderLineId,
        optionCodes: lineOptions[item.orderLineId] ?? [] }))); }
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
      await cache.invalidateQueries({ queryKey: ["task-eligible-orders"] });
      await cache.invalidateQueries({ queryKey: ["task-order-items", orderId] });
      void navigate(`/tasks/${result.result.id}`);
    } else {
      setError("message" in result ? result.message : "الحفظ جارٍ؛ انتظر نتيجة الخادم.");
      if (result.kind === "conflict") setConflict(true);
      if (result.kind === "rejected") command.current = null;
    }
  }

  if (editing && (saved.isPending || !detail && saved.data)) return <p role="status">جارٍ تحميل المهمة…</p>;
  if (editing && saved.isError && !detail) return <section role="alert">
    <h1>تعذر فتح المهمة</h1><p>{taskError(saved.error)}</p>
    <Link to={`/tasks/${encodeURIComponent(id!)}`}>عودة إلى تفاصيل المهمة</Link>
  </section>;

  return <section className="task-editor" aria-labelledby="task-editor-title">
    <header className="task-editor__hero">
      <div className="task-editor__hero-copy">
        <Link className="task-editor__back" to={detail ? `/tasks/${detail.id}` : "/tasks"}>
          العودة إلى المهام</Link>
        <p className="task-editor__eyebrow">مساحة الإنتاج</p>
        <h1 id="task-editor-title">{editing ? "تعديل المهمة" : "إنشاء مهمة"}</h1>
        <p className="task-editor__intro">{editing
          ? "راجع البنود المرتبطة وحدّث تعليمات التنفيذ وملفات التصميم."
          : "اربط المهمة ببنود الطلب، ثم أضف تعليمات التنفيذ وملفات التصميم."}</p>
      </div>
      <div className="task-editor__hero-symbol" aria-hidden="true">{editing ? "✎" : "＋"}</div>
    </header>
    {!eligible && <p className="task-editor__notice" role="status">
      هذه المهمة مقفلة أو لا تملك حق تعديلها. المرفقات للقراءة فقط.</p>}
    {editing && detail && saved.isError && <p className="task-editor__error" role="alert">
      تعذر تحديث السجل. النص غير المحفوظ باقٍ؛ افحص الاتصال ثم أعد قراءة السجل قبل الحفظ.
      <button type="button" onClick={() => { void saved.refetch(); }}>إعادة قراءة السجل (مع الاحتفاظ بالنص)</button>
    </p>}
    {stale && <p className="task-editor__error" role="alert">
      تغيرت المهمة في جلسة أخرى. النص والملفات غير المحفوظة باقية؛ تحميل النسخة الأحدث سيستبدلها.
    </p>}
    <form className="task-editor__form" onSubmit={(event) => { void save(event); }}>
      <fieldset className="task-editor__card task-editor__details" disabled={locked}
        aria-labelledby="task-editor-details-title">
        <div className="task-editor__card-heading">
          <span className="task-editor__step" aria-hidden="true">١</span>
          <div><h2 id="task-editor-details-title">تفاصيل المهمة</h2>
            <p>اكتب تعليمات واضحة تساعد الفني على تنفيذ العمل.</p></div>
        </div>
        <div className="task-editor__detail-fields">
          <label className="task-editor__field task-editor__field--wide">عنوان المهمة
            <input required maxLength={200} value={title} disabled={locked}
              placeholder="مثال: تجهيز لوحة الواجهة"
              onChange={(event) => setTitle(event.target.value)} /></label>
          <label className="task-editor__field task-editor__field--wide">مهلة التسليم (بالساعات)
            <input required type="number" min="1" max="8760" step="1" inputMode="numeric"
              value={deliveryHours} disabled={locked}
              onChange={(event) => setDeliveryHours(event.target.value)} />
            <small>يبدأ العد من وقت إنشاء المهمة.</small>
          </label>
          <label className="task-editor__field">الوصف (اختياري)
            <textarea rows={4} maxLength={5000} value={description} disabled={locked}
              placeholder="وصف العمل المطلوب"
              onChange={(event) => setDescription(event.target.value)} /></label>
          <label className="task-editor__field">شروط التنفيذ (اختياري)
            <textarea rows={4} maxLength={2000} value={conditions} disabled={locked}
              placeholder="المقاسات، الخامة أو متطلبات التسليم"
              onChange={(event) => setConditions(event.target.value)} /></label>
        </div>
      </fieldset>
      {editing ? <section className="task-editor__card task-editor__order" aria-labelledby="task-editor-order-title">
        <div className="task-editor__card-heading">
          <span className="task-editor__step" aria-hidden="true">٢</span>
          <div><h2 id="task-editor-order-title">بنود الطلب المرتبطة</h2>
            <p>بنود الطلب المحفوظة لهذه المهمة.</p></div>
        </div>
        {detail?.orderNumber && <p className="task-editor__selected-order">
          طلب رقم <bdi dir="ltr">{detail.orderNumber}</bdi></p>}
        {orderItems.length === 0 && <p className="task-editor__empty">
          مهمة قديمة بلا بنود طلب مرتبطة.</p>}
      </section> : <fieldset className="task-editor__card task-editor__order" disabled={locked}
        aria-labelledby="task-editor-order-title">
        <div className="task-editor__card-heading">
          <span className="task-editor__step" aria-hidden="true">٢</span>
          <div><h2 id="task-editor-order-title">الطلب وبنوده</h2>
            <p>اختر طلباً مسدداً جزئياً أو بالكامل أنشأته لتحديد بنود المهمة.</p></div>
        </div>
        <div className="task-editor__order-fields">
          <label className="task-editor__field">الطلب
            <select required value={unavailableOrder ? "" : orderId ?? ""} onChange={(event) => {
              const nextId = event.target.value || null;
              discardLineFiles(Object.keys(lineFiles));
              setOrderId(nextId); setOrderLineIds([]);
            }}>
              <option value="">اختر طلباً أنشأته</option>
              {orderChoices.map((order) => <option key={order.id} value={order.id}>
                {order.number} — {order.customerName} — {order.itemNames}
                ({order.availableItems} بنود متاحة)
              </option>)}
            </select>
          </label>
        </div>
        {eligibleOrders.isError && <p className="task-editor__error" role="alert">
          تعذر تحميل الطلبات المتاحة.</p>}
        {eligibleOrders.data?.length === 0 && <p className="task-editor__empty">
          لا توجد طلبات مسددة جزئياً أو بالكامل ولها بنود متاحة.</p>}
        {unavailableOrder && <p className="task-editor__error" role="alert">
          الطلب المحدد غير مؤهل لإنشاء مهمة. اختر طلباً مسدداً جزئياً أو بالكامل وله بنود متاحة.
        </p>}
      </fieldset>}
      <fieldset className="task-editor__card task-editor__items"
        disabled={locked || editing || availableItems.isPending}
        aria-labelledby="task-editor-items-title">
        <div className="task-editor__card-heading">
          <span className="task-editor__step" aria-hidden="true">٣</span>
          <div><h2 id="task-editor-items-title">بنود الطلب للمهمة</h2>
            <p>{editing ? "تفاصيل البنود المرتبطة" : "اختر بنداً واحداً على الأقل."}</p></div>
        </div>
        {availableItems.isError && !editing && <p className="task-editor__error" role="alert">
          تعذر تحميل بنود الطلب.</p>}
        {!orderId && <p className="task-editor__empty">اختر طلباً في البطاقة السابقة لعرض بنوده.</p>}
        <div className="task-editor__item-list">
          {orderItems.map((item) => <label className="task-editor__item" key={item.orderLineId}>
            {!editing && <input type="checkbox" disabled={!item.available}
              checked={orderLineIds.includes(item.orderLineId)}
              onChange={(event) => {
                if (!event.target.checked) discardLineFiles([item.orderLineId]);
                setOrderLineIds((current) => event.target.checked
                  ? [...current, item.orderLineId]
                  : current.filter((id) => id !== item.orderLineId));
              }} />}
            <span className="task-editor__item-copy">
              <strong>{item.nameAr}</strong>
              <span>الكمية <bdi dir="ltr">{item.quantity}</bdi> {item.unit}
                {item.itemCount > 1 && <> · عدد القطع {item.itemCount}</>}
                {item.lengthCm && <> · الطول {item.lengthCm} سم</>}
                {item.widthCm && <> · العرض {item.widthCm} سم</>}
                {item.selectedOptionLabels && <> · المواصفات {item.selectedOptionLabels}</>}
                {item.note && <> · ملاحظة {item.note}</>}
                {!item.available && !editing && <> · استُخدم في إنشاء مهمة مسبقاً</>}
              </span>
            </span>
            {item.grossAmount && <span className="task-editor__item-price">
              <SarAmount value={item.grossAmount} /></span>}
          </label>)}
        </div>
      </fieldset>
      <fieldset className="task-editor__card task-editor__options" disabled={locked}
        aria-labelledby="task-editor-options-title">
        <div className="task-editor__card-heading">
          <span className="task-editor__step" aria-hidden="true">٤</span>
          <div><h2 id="task-editor-options-title">خيارات التطبيق</h2>
            <p>اختر خيارات التطبيق لكل بند من بنود المهمة على حدة.</p></div>
        </div>
        {availableOptions.isPending && <p role="status">جارٍ تحميل خيارات التطبيق…</p>}
        {availableOptions.isError && <p className="task-editor__error" role="alert">
          تعذر تحميل الخيارات المتاحة. الخيارات المحفوظة لا تزال ظاهرة؛ حدّث الصفحة للمحاولة مجدداً.
        </p>}
        {selectedItems.length === 0 && <p className="task-editor__empty">اختر بنود المهمة أولاً.</p>}
        {selectedItems.map((line) => <div className="task-editor__line-group" key={line.orderLineId}>
          <h3>{line.nameAr}</h3>
          <div className="task-editor__option-list">
            {selectableOptions.map((item) => <label className="task-editor__option"
                key={`${line.orderLineId}-${item.code}`}>
              <input type="checkbox" checked={(lineOptions[line.orderLineId] ?? []).includes(item.code)}
                disabled={!availableOptions.data?.some((current) => current.code === item.code)
                  && !(lineOptions[line.orderLineId] ?? []).includes(item.code)}
                onChange={(event) => setLineOptions((current) => {
                  const codes = current[line.orderLineId] ?? [];
                  return { ...current, [line.orderLineId]: event.target.checked
                    ? [...codes, item.code] : codes.filter((code) => code !== item.code) };
                })} />
              <span>{item.label}{!availableOptions.data?.some((current) => current.code === item.code)
                && <small>خيار محفوظ لم يعد متاحاً للمهام الجديدة</small>}</span>
            </label>)}
          </div>
        </div>)}
        {options.length > 0 && <div className="task-editor__line-group">
          <h3>خيارات عامة محفوظة من إصدار سابق</h3>
          <div className="task-editor__option-list">{selectableOptions.map((item) =>
            <label className="task-editor__option" key={`legacy-${item.code}`}>
              <input type="checkbox" checked={options.includes(item.code)}
                disabled={Boolean(orderId) && !options.includes(item.code)}
                onChange={(event) => setOptions((current) => event.target.checked
                  ? [...current, item.code] : current.filter((code) => code !== item.code))} />
              <span>{item.label}</span>
            </label>)}</div>
        </div>}
      </fieldset>
      <section className="task-editor__card task-editor__files" aria-labelledby="task-editor-files-title">
        <div className="task-editor__card-heading">
          <span className="task-editor__step" aria-hidden="true">٥</span>
          <div><h2 id="task-editor-files-title">ملفات التصميم</h2>
            <p>أرفق الملفات ببندها. يلزم ملف تصميم واحد على الأقل للمهمة وبحد أقصى عشرة ملفات إجمالاً.</p></div>
        </div>
        {selectedItems.length === 0 && <p className="task-editor__empty">اختر بنود المهمة أولاً.</p>}
        {selectedItems.map((line) => <div className="task-editor__line-group"
            key={line.orderLineId}>
          <UploadField files={lineFiles[line.orderLineId] ?? []}
            onChange={changeLineFiles(line.orderLineId)} totalFiles={totalFiles}
            itemName={line.nameAr} disabled={locked || connection !== "online"} />
        </div>)}
        {files.length > 0 && <div className="task-editor__line-group">
          <h3>ملفات عامة محفوظة من إصدار سابق</h3>
          <UploadField files={files} onChange={setFiles} totalFiles={totalFiles}
            allowNewFiles={!orderId}
            disabled={locked || connection !== "online"} />
        </div>}
      </section>
      <footer className="task-editor__actions">
        <div className="task-editor__save-copy">
          <strong>{editing ? "جاهز لحفظ التعديل؟" : "جاهز لحفظ المهمة؟"}</strong>
          <span>تُعتمد تعليمات الإنتاج والملفات بعد تأكيد الحفظ.</span>
        </div>
        {error && <p className="task-editor__error" role="alert">{error}</p>}
        {conflict && detail && <Link to={`/tasks/${detail.id}`}>
          حدث تعارض في حالة المهمة أو نسختها؛ افتح التفاصيل المحدّثة قبل إعادة المحاولة.
        </Link>}
        {uncertainEdit && detail && <p role="status">
          نتيجة التعديل غير مؤكدة. افتح المهمة وتحقق من النسخة والمرفقات قبل إعادة الإرسال.
        </p>}
        {editing && (stale || conflict) && !uncertainEdit && <button type="button"
          disabled={busy || connection !== "online"}
          onClick={() => { void saved.refetch().then((result) => {
            if (result.isSuccess && result.data) {
              loadSnapshot(result.data); setConflict(false); setError("");
            }
          }); }}>تحميل أحدث نسخة (سيُستبدل النص غير المحفوظ)</button>}
        {uncertainCreate && <button type="button" disabled={busy || connection !== "online"}
          onClick={() => { void submitCreate(true); }}>التحقق من نتيجة الحفظ بالمفتاح نفسه</button>}
        <button className="task-editor__submit" type="submit"
          disabled={locked || connection !== "online" || editing && saved.isError}>
          {busy ? "جارٍ الحفظ…" : editing ? "حفظ تعديل المهمة" : "حفظ المهمة وربط الملفات"}
        </button>
      </footer>
    </form>
  </section>;
}
