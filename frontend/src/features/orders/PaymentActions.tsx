import { useState } from "react";
import { prepareCommand, type CommandState } from "../../shared/api/commands";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import type { OrderDetail } from "./ordersApi";

type ConfirmedPayment = { id: string; orderId: string; receiptId: string;
  receiptNumber: string; grossAmount: string; orderVersion: number };

/** The server supplies the amount and retains a payment-time print document. */
export function PaymentActions({ order, writable, onRefresh }: {
  order: OrderDetail; writable: boolean; onRefresh: () => Promise<void>;
}) {
  const [intent] = useState(() => prepareCommand<ConfirmedPayment>(
    `payment:${order.id}`, { operation: "payments.confirm",
      path: `/api/v1/orders/${encodeURIComponent(order.id)}/payment`, method: "POST" }));
  const [state, setState] = useState<CommandState<ConfirmedPayment>>(intent.state);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);

  async function run(reconcile: boolean) {
    if (busy || !writable) return;
    setBusy(true);
    try {
      const result = reconcile ? await intent.reconcile() : await intent.submit();
      setState(result);
      if (result.kind === "confirmed" || result.kind === "uncertain") setConfirming(false);
      if (result.kind !== "unsubmitted") await onRefresh();
    } finally { setBusy(false); }
  }

  return <section id="order-payment-action" aria-label="تأكيد السداد" className="order-actions__payment">
    <div className="order-detail__action-heading">
      <span className="order-detail__action-icon order-detail__action-icon--green" aria-hidden="true">✓</span>
      <div><h2>تأكيد السداد</h2><p>تسجيل المبلغ المستلم وتجهيز الفاتورة الضريبية</p></div>
    </div>
    {order.status === "PENDING_PAYMENT" && state.kind !== "uncertain"
      && state.kind !== "confirmed" && <button type="button" disabled={!writable || busy
        || state.kind === "conflict" || state.kind === "rejected"}
        onClick={() => setConfirming(true)}>تأكيد السداد</button>}
    {state.kind === "uncertain" && <div role="alert">
      <p>{state.message} قد يكون السداد سُجل بالفعل. تحقق من النتيجة بالمفتاح نفسه.</p>
      <button type="button" disabled={!writable || busy} onClick={() => { void run(true); }}>
        {busy ? "جارٍ التحقق…" : "التحقق من نتيجة السداد بالمفتاح نفسه"}</button>
    </div>}
    {state.kind === "confirmed" && <p role="status">تم تسجيل تأكيد السداد في النظام.</p>}
    {(state.kind === "conflict" || state.kind === "rejected" || state.kind === "unsubmitted")
      && <p role="alert">{state.message}</p>}
    {confirming && order.status === "PENDING_PAYMENT" && <ConfirmationDialog
      title="تأكيد السداد" confirmLabel="نعم، أكد السداد" busy={busy}
      confirmDisabled={!writable || state.kind === "uncertain"
        || state.kind === "conflict" || state.kind === "rejected"}
      error={state.kind === "conflict" || state.kind === "rejected"
        || state.kind === "unsubmitted" ? state.message : undefined}
      onCancel={() => setConfirming(false)} onConfirm={() => { void run(false); }}>
      <p>طلب رقم <OrderNumber value={order.number} />. المبلغ الكامل المحفوظ في الخادم:
        {" "}<strong><SarAmount value={order.grossTotal} /></strong>.</p>
      <p>يسجل هذا الإجراء سداداً كاملاً تم استلامه خارج النظام؛ لا ينقل النظام أموالاً.
        سيُجهز ملف الفاتورة الضريبية لهذا المبلغ، ولا يمكن إلغاء تأكيد السداد من هذه الشاشة.</p>
    </ConfirmationDialog>}
  </section>;
}
