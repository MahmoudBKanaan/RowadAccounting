import { useRef, useState } from "react";
import { CommandIntent, type CommandState } from "../../shared/api/commands";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { TextAreaField } from "../../shared/forms/Fields";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import type { OrderDetail } from "./ordersApi";

type ConfirmedRefund = { id: string; orderId: string; paymentId: string;
  grossAmount: string; orderVersion: number };

/** Only an optional note is sent; the original full payment supplies all amounts. */
export function RefundDialog({ order, writable, onRefresh }: {
  order: OrderDetail; writable: boolean; onRefresh: () => Promise<void>;
}) {
  const [open, setOpen] = useState(false);
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [state, setState] = useState<CommandState<ConfirmedRefund> | null>(null);
  const intent = useRef<CommandIntent<ConfirmedRefund> | null>(null);

  function changeNote(value: string) {
    setNote(value);
    if (state?.kind === "unsubmitted" || state?.kind === "rejected") {
      intent.current = null;
      setState(null);
    }
  }

  async function run(reconcile: boolean) {
    if (busy || !writable) return;
    if (!intent.current) {
      if (reconcile) return;
      intent.current = new CommandIntent<ConfirmedRefund>({ operation: "refunds.confirm",
        path: `/api/v1/orders/${encodeURIComponent(order.id)}/refund`, method: "POST",
        body: { note: note.trim() || null } });
    }
    setBusy(true);
    try {
      const result = reconcile ? await intent.current.reconcile() : await intent.current.submit();
      setState(result);
      if (result.kind === "confirmed" || result.kind === "uncertain") setOpen(false);
      if (result.kind !== "unsubmitted") await onRefresh();
    } finally { setBusy(false); }
  }

  return <section id="order-refund-action" aria-label="تأكيد الاسترداد" className="order-actions__refund">
    <div className="order-detail__action-heading">
      <span className="order-detail__action-icon order-detail__action-icon--amber" aria-hidden="true">↶</span>
      <div><h2>الاسترداد</h2><p>تسجيل الاسترداد الكامل للطلب المدفوع</p></div>
    </div>
    {order.status === "PAID" && state?.kind !== "uncertain"
      && state?.kind !== "confirmed" && <button type="button" disabled={!writable || busy
        || state?.kind === "conflict" || state?.kind === "rejected"}
        onClick={() => setOpen(true)}>تأكيد الاسترداد</button>}
    {state?.kind === "uncertain" && <div role="alert">
      <p>{state.message} قد يكون الاسترداد سُجل بالفعل. تحقق من النتيجة بالمفتاح نفسه.</p>
      <button type="button" disabled={!writable || busy} onClick={() => { void run(true); }}>
        {busy ? "جارٍ التحقق…" : "التحقق من نتيجة الاسترداد بالمفتاح نفسه"}</button>
    </div>}
    {state?.kind === "confirmed" && <p role="status">تم تسجيل الاسترداد الكامل في النظام.</p>}
    {(state?.kind === "conflict" || state?.kind === "rejected" || state?.kind === "unsubmitted")
      && <p role="alert">{state.message}</p>}
    {open && order.status === "PAID" && <ConfirmationDialog title="تأكيد الاسترداد الكامل"
      confirmLabel="نعم، أكد الاسترداد" destructive busy={busy}
      confirmDisabled={!writable || state?.kind === "uncertain"
        || state?.kind === "conflict" || state?.kind === "rejected"}
      error={state?.kind === "conflict" || state?.kind === "rejected"
        || state?.kind === "unsubmitted" ? state.message : undefined}
      onCancel={() => setOpen(false)} onConfirm={() => { void run(false); }}>
      <p>طلب رقم <OrderNumber value={order.number} />. المبلغ الكامل للسداد الأصلي:
        {" "}<strong><SarAmount value={order.payment?.grossAmount ?? order.grossTotal} /></strong>.</p>
      <p>يسجل هذا الإجراء استرداد المبلغ كاملاً بعد تنفيذه خارج النظام. سيبقى الطلب
        والإيصال والفاتورة محفوظين، ولا توجد عملية عكس للاسترداد هنا.</p>
      <TextAreaField label="ملاحظة الاسترداد" optional value={note}
        onChange={changeNote} maxLength={1000} disabled={busy || state?.kind === "uncertain"
          || state?.kind === "confirmed" || state?.kind === "conflict"} />
    </ConfirmationDialog>}
  </section>;
}
