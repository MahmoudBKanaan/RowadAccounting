import { useState } from "react";
import { prepareCommand, type CommandState } from "../../shared/api/commands";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import type { IssuedInvoice, OrderDetail } from "./ordersApi";

/** Issuance changes order state; printing is deliberately elsewhere. */
export function InvoiceActions({ order, canIssue, writable, onRefresh }: {
  order: OrderDetail; canIssue: boolean; writable: boolean;
  onRefresh: () => Promise<void>;
}) {
  const [intent] = useState(() => prepareCommand<IssuedInvoice>(
    `invoice-issue:${order.id}`, { operation: "invoices.issue",
      path: `/api/v1/orders/${encodeURIComponent(order.id)}/invoice`, method: "POST" }));
  const [state, setState] = useState<CommandState<IssuedInvoice>>(intent.state);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const issued = order.invoiceIssued || state.kind === "confirmed";

  async function run(reconcile: boolean) {
    if (busy || !writable) return;
    setBusy(true);
    try {
      const result = reconcile ? await intent.reconcile() : await intent.submit();
      setState(result);
      if (result.kind === "confirmed") setConfirming(false);
      // On a lost response, the scoped order read may already show the frozen invoice.
      // The same-key reconciliation remains available until the command is confirmed.
      if (result.kind !== "unsubmitted") await onRefresh();
    } finally { setBusy(false); }
  }

  if (!canIssue && !issued && state.kind !== "uncertain") return null;
  return <section id="order-invoice-action" aria-label="إصدار الفاتورة" className="order-actions__invoice">
    <div className="order-detail__action-heading">
      <span className="order-detail__action-icon" aria-hidden="true">✦</span>
      <div><h2>إصدار الفاتورة</h2><p>إنشاء الفاتورة من تفاصيل الطلب المحفوظة</p></div>
    </div>
    {issued && <p role="status">صدرت الفاتورة، وأصبحت بيانات الطلب مقفلة. الطباعة إجراء منفصل.</p>}
    {!issued && canIssue && state.kind !== "uncertain" && <button type="button"
      disabled={!writable || busy || state.kind === "sending"}
      onClick={() => setConfirming(true)}>إصدار الفاتورة</button>}
    {state.kind === "uncertain" && <div role="alert">
      <p>{state.message} قد تكون الفاتورة صدرت بالفعل؛ لا تبدأ إصداراً جديداً.</p>
      <button type="button" disabled={!writable || busy}
        onClick={() => { void run(true); }}>
        {busy ? "جارٍ التحقق…" : "التحقق من نتيجة الإصدار بالمفتاح نفسه"}</button>
    </div>}
    {(state.kind === "conflict" || state.kind === "rejected" || state.kind === "unsubmitted")
      && <p role="alert">{state.message}</p>}
    {confirming && !issued && <ConfirmationDialog title="تأكيد إصدار الفاتورة"
      confirmLabel="نعم، أصدر الفاتورة" destructive busy={busy}
      confirmDisabled={!writable || !canIssue || state.kind === "uncertain"
        || state.kind === "conflict" || state.kind === "rejected"}
      error={state.kind === "conflict" || state.kind === "rejected"
        || state.kind === "unsubmitted" ? state.message : undefined}
      onCancel={() => setConfirming(false)} onConfirm={() => { void run(false); }}>
      <p>إصدار الفاتورة سيقفل بيانات الطلب نهائياً. هل تريد المتابعة؟</p>
      <p>طلب رقم <OrderNumber value={order.number} />. هذه هي الإجماليات المحفوظة من الخادم:</p>
      <dl className="order-detail__totals">
        <div><dt>قبل الخصم</dt><dd><SarAmount value={order.totalBeforeDiscount} /></dd></div>
        <div><dt>الخصم</dt><dd><SarAmount value={order.discountAmount} /></dd></div>
        <div><dt>الصافي</dt><dd><SarAmount value={order.netAmount} /></dd></div>
        <div><dt>ضريبة القيمة المضافة</dt><dd><SarAmount value={order.vatAmount} /></dd></div>
        <div><dt>الإجمالي الشامل</dt><dd><SarAmount value={order.grossTotal} /></dd></div>
      </dl>
      <p>الإصدار لا يؤكد السداد، والطباعة لا تصدر الفاتورة.</p>
    </ConfirmationDialog>}
  </section>;
}
