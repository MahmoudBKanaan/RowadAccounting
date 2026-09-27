import { useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useParams } from "react-router";
import { ApiError } from "../../shared/api/client";
import { CommandIntent, finishCommand, prepareCommand,
  type CommandState } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { LtrValue, SarAmount } from "../../shared/format/identifiers";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { TaskAttachments } from "./TaskAttachments";
import { allowedTaskAction, getTask, taskActionSpec,
  type TaskOutcome, type TaskStatus } from "./taskApi";
import { TaskDeadline } from "./TaskDeadline";
import "./tasks.css";

type ExecutionAction = "START" | "COMPLETE" | "FAIL";
type Pending = { action: ExecutionAction; id: string; intent: CommandIntent<TaskOutcome> };
const badges = { CREATED: "created", IN_PROGRESS: "in_progress",
  COMPLETED: "completed", FAILED: "failed" } as const;
const outcomes: Record<TaskStatus, string> = {
  CREATED: "لم يبدأ التنفيذ بعد.",
  IN_PROGRESS: "لا يحق إنهاء هذه المهمة إلا للفني المسندة إليه.",
  COMPLETED: "اكتملت المهمة نهائياً ولا يمكن إعادة فتحها أو تعديل ملفاتها.",
  FAILED: "سُجل الفشل نهائياً. إذا لزم عمل جديد، تُنشأ مهمة مستقلة.",
};

/** Server action hints control presentation; the API independently rechecks each command. */
export function TaskDetail() {
  const { id } = useParams();
  const cache = useQueryClient();
  const connection = useConnectionState();
  const task = useQuery({ queryKey: ["task-detail", id], retry: false,
    enabled: Boolean(id), queryFn: ({ signal }) => getTask(id!, signal) });
  const [dialog, setDialog] = useState<"COMPLETE" | "FAIL" | null>(null);
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [commandState, setCommandState] = useState<CommandState<TaskOutcome> | null>(null);
  const pending = useRef<Pending | null>(null);
  const reasonInput = useRef<HTMLTextAreaElement>(null);

  useEffect(() => { if (dialog === "FAIL") reasonInput.current?.focus(); }, [dialog]);

  async function refreshTask() {
    await cache.invalidateQueries({ queryKey: ["task-detail", id] });
    await cache.invalidateQueries({ queryKey: ["tasks"] });
  }

  async function send(action: ExecutionAction, reconcile = false) {
    const detail = task.data;
    if (!detail || busy || connection !== "online") return;
    if (!reconcile && !allowedTaskAction(detail, action)) return;
    if (action === "FAIL" && !reconcile && (!reason.trim() || reason.trim().length > 2000)) {
      setCommandState({ kind: "rejected", key: "", message:
        "اكتب سبباً واضحاً للفشل من حرف إلى ٢٠٠٠ حرف." });
      return;
    }
    setBusy(true);
    try {
      let current = pending.current;
      if (!current) {
        const intentId = `task:${detail.id}:${action}`;
        current = { action, id: intentId,
          intent: prepareCommand<TaskOutcome>(intentId,
            taskActionSpec(detail.id, action, reason)) };
        pending.current = current;
      }
      if (current.action !== action) throw new Error("تحقق من نتيجة الإجراء السابق أولاً.");
      const result = reconcile ? await current.intent.reconcile() : await current.intent.submit();
      setCommandState(result);
      if (result.kind === "confirmed") {
        finishCommand(current.id);
        pending.current = null;
        setDialog(null); setReason("");
        await refreshTask();
      } else if (result.kind === "conflict" || result.kind === "rejected") {
        finishCommand(current.id);
        pending.current = null;
        setDialog(null);
        await refreshTask();
      } else if (result.kind === "uncertain" || result.kind === "unsubmitted") {
        setDialog(null); // Keep the intent and reason in memory; expose its retry outside the modal.
      }
    } catch (failure) {
      setCommandState({ kind: "rejected", key: "", message: failure instanceof Error
        ? failure.message : "تعذر تنفيذ الإجراء. حدّث المهمة وحاول مجدداً." });
    } finally { setBusy(false); }
  }

  function dismissDialog() {
    if (busy || pending.current) return;
    setDialog(null);
  }

  if (task.isPending) return <section role="status">جارٍ تحميل المهمة…</section>;
  if (task.isError) return <section role="alert">
    <h1>تعذر عرض المهمة</h1>
    <p>{task.error instanceof ApiError && task.error.status === 404
      ? "لم تعد المهمة متاحة لحسابك أو لم يُعثر عليها."
      : task.error instanceof Error ? task.error.message : "تعذر الاتصال بالخادم المحلي."}</p>
    <button type="button" onClick={() => { void task.refetch(); }}>تحديث</button>
  </section>;
  const detail = task.data;
  const lineOptions = detail.lineOptions ?? [];
  const canStart = allowedTaskAction(detail, "START");
  const canComplete = allowedTaskAction(detail, "COMPLETE");
  const canFail = allowedTaskAction(detail, "FAIL");
  const canEdit = allowedTaskAction(detail, "UPDATE");
  const commandBusy = busy || connection !== "online" || Boolean(pending.current);

  return <section className="task-detail" aria-labelledby="task-detail-title">
    <header className="task-detail__hero">
      <div className="task-detail__hero-copy">
        <Link className="task-detail__back" to="/tasks">العودة إلى المهام</Link>
        <p className="task-detail__eyebrow">تفاصيل المهمة <LtrValue>{detail.displayNumber}</LtrValue></p>
        <div className="task-detail__heading"><div>
          <h1 id="task-detail-title">{detail.title}</h1>
        </div><StatusBadge status={badges[detail.status]} /></div>
        <p className="task-detail__outcome" role="status">{outcomes[detail.status]}</p>
      </div>
      <div className="task-detail__hero-schedule">
        <span>موعد التسليم</span>
        <strong><TaskDeadline deadline={detail.deliveryDeadlineAt}
          active={detail.status === "CREATED" || detail.status === "IN_PROGRESS"} /></strong>
        {detail.deliveryHours != null && <small>مهلة التنفيذ: {detail.deliveryHours} ساعة</small>}
      </div>
    </header>
    <section className="task-detail__card" aria-labelledby="task-facts-title">
      <div className="task-detail__card-heading">
        <span className="task-detail__card-mark" aria-hidden="true">01</span>
        <div><h2 id="task-facts-title">بيانات المهمة</h2>
          <p>المسؤولون والمواعيد المسجلة لهذه المهمة</p></div>
      </div>
      <dl className="task-detail__facts">
        <div><dt>المنشئ</dt><dd>{detail.creatorName}</dd></div>
        <div><dt>الفني المسند</dt><dd>{detail.technicianName ?? "لم يُسند بعد"}</dd></div>
        <div><dt>أُنشئت</dt><dd>{formatRiyadhDateTime(detail.createdAt)}</dd></div>
        <div><dt>مهلة التسليم</dt><dd>{detail.deliveryHours == null ? "لم تُحدد" :
          `${detail.deliveryHours} ساعة`}</dd></div>
        <div><dt>موعد التسليم</dt><dd><TaskDeadline deadline={detail.deliveryDeadlineAt}
          active={detail.status === "CREATED" || detail.status === "IN_PROGRESS"} /></dd></div>
        {detail.startedAt && <div><dt>بدأ التنفيذ</dt>
          <dd>{formatRiyadhDateTime(detail.startedAt)}</dd></div>}
        {detail.endedAt && <div><dt>انتهى التنفيذ</dt>
          <dd>{formatRiyadhDateTime(detail.endedAt)}</dd></div>}
      </dl>
    </section>
    {detail.orderId && <section className="task-detail__card task-detail__order"
      aria-labelledby="task-order-items-title">
      <div className="task-detail__card-heading">
        <span className="task-detail__card-mark task-detail__card-mark--green" aria-hidden="true">02</span>
        <div><h2 id="task-order-items-title">بنود الطلب المرتبطة</h2>
          <p>طلب رقم <bdi dir="ltr">{detail.orderNumber}</bdi></p></div>
        {detail.items.some((item) => item.grossAmount !== null) &&
          <Link className="task-detail__order-link" to={`/orders/${detail.orderId}`}>عرض الطلب</Link>}
      </div>
      <ol className="task-detail__items">{detail.items.map((item) => <li key={item.orderLineId}>
        <div className="task-detail__item-heading"><strong>{item.nameAr}</strong>
          {item.grossAmount && <span><SarAmount value={item.grossAmount} /></span>}</div>
        <dl>
          <div><dt>الكمية</dt><dd><bdi dir="ltr">{item.quantity}</bdi> {item.unit}</dd></div>
          {item.itemCount > 1 && <div><dt>عدد القطع</dt><dd>{item.itemCount}</dd></div>}
          {item.lengthCm && <div><dt>الطول</dt><dd>{item.lengthCm} سم</dd></div>}
          {item.widthCm && <div><dt>العرض</dt><dd>{item.widthCm} سم</dd></div>}
          {item.selectedOptionLabels && <div><dt>المواصفات</dt><dd>{item.selectedOptionLabels}</dd></div>}
          {item.note && <div><dt>ملاحظة</dt><dd>{item.note}</dd></div>}
          {lineOptions.some((option) => option.orderLineId === item.orderLineId) &&
            <div><dt>خيارات التطبيق</dt><dd>{lineOptions
              .filter((option) => option.orderLineId === item.orderLineId)
              .map((option) => option.label).join("، ")}</dd></div>}
          {item.grossAmount && <div><dt>إجمالي البند</dt>
            <dd><SarAmount value={item.grossAmount} /></dd></div>}
        </dl>
      </li>)}</ol>
    </section>}
    <div className="task-detail__content">
      {detail.description && <section className="task-detail__card">
        <div className="task-detail__card-heading"><span className="task-detail__card-mark"
          aria-hidden="true">✦</span><h2>الوصف</h2></div>
        <p className="task-detail__prose">{detail.description}</p></section>}
      {detail.conditions && <section className="task-detail__card">
        <div className="task-detail__card-heading"><span className="task-detail__card-mark"
          aria-hidden="true">✓</span><h2>شروط التنفيذ</h2></div>
        <p className="task-detail__prose">{detail.conditions}</p></section>}
      <section className="task-detail__card">
        <div className="task-detail__card-heading"><span className="task-detail__card-mark"
          aria-hidden="true">◈</span><h2>خيارات التطبيق</h2></div>
        {detail.applicationOptions.length ? <ul className="task-detail__options">
          {detail.applicationOptions.map((option) =>
            <li key={option.code}>{option.label}</li>)}</ul>
          : <p className="task-detail__empty">{lineOptions.length
            ? "خيارات التطبيق موضحة بجانب كل بند طلب."
            : "لم تُحدد خيارات تطبيق."}</p>}
      </section>
      {detail.failureReason && <section className="task-detail__card task-detail__failure">
        <div className="task-detail__card-heading"><span className="task-detail__card-mark"
          aria-hidden="true">!</span><h2>سبب الفشل</h2></div>
        <p className="task-detail__prose">{detail.failureReason}</p></section>}
    </div>
    <TaskAttachments attachments={detail.attachments} items={detail.items} />
    {(canEdit || canStart || canComplete || canFail) && <section className="task-detail__card task-detail__action-card"
      aria-label="إجراءات المهمة">
      <div className="task-detail__card-heading">
        <span className="task-detail__card-mark task-detail__card-mark--green" aria-hidden="true">↗</span>
        <div><h2>إجراءات المهمة</h2><p>الإجراءات المتاحة لحسابك في الحالة الحالية</p></div>
      </div>
      <div className="task-detail__actions">
        {canEdit && <Link to={`/tasks/${encodeURIComponent(detail.id)}/edit`}>
          تعديل المهمة ومرفقاتها</Link>}
        {canStart && <button type="button" className="task-detail__action--positive" disabled={commandBusy}
          onClick={() => { void send("START"); }}>بدء التنفيذ</button>}
        {canComplete && <button type="button" className="task-detail__action--positive" disabled={commandBusy}
          onClick={() => { setCommandState(null); setDialog("COMPLETE"); }}>إكمال المهمة</button>}
        {canFail && <button type="button" className="task-detail__action--fail" disabled={commandBusy}
          onClick={() => { setCommandState(null); setDialog("FAIL"); }}>تسجيل فشل المهمة</button>}
      </div>
    </section>}
    {connection !== "online" && <p role="status">
      الاتصال أو الكتابة غير متاحين حالياً. يمكنك قراءة المهمة، لكن لا ترسل إجراءً جديداً.
    </p>}
    {commandState && commandState.kind !== "confirmed" && <div role="alert">
      <p>{"message" in commandState ? commandState.message : "نتيجة الإجراء غير واضحة."}</p>
      {commandState.kind === "uncertain" && pending.current && <button type="button"
        disabled={busy || connection !== "online"}
        onClick={() => { void send(pending.current!.action, true); }}>
        التحقق من النتيجة بالمفتاح نفسه</button>}
      {commandState.kind === "unsubmitted" && pending.current && <button type="button"
        disabled={busy || connection !== "online"}
        onClick={() => { void send(pending.current!.action); }}>إرسال الإجراء عند عودة الاتصال</button>}
      {commandState.kind === "conflict" && <button type="button"
        onClick={() => { void refreshTask(); }}>تحديث المهمة</button>}
    </div>}
    {dialog && <ConfirmationDialog title={dialog === "COMPLETE" ? "تأكيد إكمال المهمة" :
        "تسجيل فشل المهمة"} confirmLabel={dialog === "COMPLETE" ?
        "تأكيد الإكمال" : "تأكيد تسجيل الفشل"} busy={busy}
      confirmDisabled={connection !== "online" || Boolean(pending.current)}
      error={commandState?.kind === "rejected" ? commandState.message : undefined}
      onCancel={dismissDialog} onConfirm={() => { void send(dialog); }}>
        <p>{dialog === "COMPLETE"
          ? "سيُغلق التنفيذ نهائياً. لا يمكن إعادة فتح المهمة أو تعديل الملفات بعد الإكمال."
          : "سيُغلق التنفيذ بوصفه فاشلاً نهائياً. اكتب السبب؛ أي عمل لاحق يحتاج مهمة جديدة مستقلة."}</p>
        {dialog === "FAIL" && <label>سبب الفشل
          <textarea ref={reasonInput} required maxLength={2000} value={reason}
            disabled={busy || Boolean(pending.current)}
            onChange={(event) => setReason(event.target.value)} /></label>}
    </ConfirmationDialog>}
  </section>;
}
