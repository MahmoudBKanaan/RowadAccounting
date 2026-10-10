import { useRef, useState } from "react";
import { type CommandIntent, type CommandState, preparePaymentCommand,
  finishCommand, discardUnsubmittedCommand, unresolvedCommands } from "../../shared/api/commands";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { normalizeDecimalInput } from "../../shared/format/money";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import type { OrderDetail } from "./ordersApi";

type ConfirmedPayment = { id: string; orderId: string; receiptId: string;
  receiptNumber: string; grossAmount: string; orderVersion: number;
  orderStatus: string; totalPaid: string; remainingBalance: string };

function toCents(value: string): bigint | null {
  if (!/^(0|[1-9][0-9]*)(?:\.[0-9]{1,2})?$/.test(value)) return null;
  const [whole, fraction = ""] = value.split(".");
  return BigInt(whole) * 100n + BigInt(fraction.padEnd(2, "0") || "0");
}

/** Cashier records a received amount against the remaining order balance. */
export function PaymentActions({ order, writable, onRefresh }: {
  order: OrderDetail; writable: boolean; onRefresh: () => Promise<void>;
}) {
  const intentId = `payment:${order.id}`;
  const intent = useRef<CommandIntent<ConfirmedPayment> | null>(
    unresolvedCommands<ConfirmedPayment>("payments.confirm").find(entry => entry.id === intentId)?.intent ?? null);
  const [state, setState] = useState<CommandState<ConfirmedPayment> | null>(intent.current?.state ?? null);
  const [amount, setAmount] = useState(order.remainingBalance);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const entered = toCents(normalizeDecimalInput(amount.trim()));
  const remaining = toCents(order.remainingBalance);
  const valid = entered !== null && entered > 0n && remaining !== null && entered <= remaining;
  const canPay = order.status === "PENDING_PAYMENT" || order.status === "PARTIALLY_PAID";

  function changeAmount(value: string) {
    if (busy || intent.current?.state.kind === "sending" || intent.current?.state.kind === "uncertain") return;
    if (intent.current) {
      if (["ready", "unsubmitted"].includes(intent.current.state.kind)) discardUnsubmittedCommand(intentId);
      else finishCommand(intentId);
    }
    intent.current = null; setAmount(value); setState(null);
  }

  async function run(reconcile: boolean) {
    if (busy || !writable || (!reconcile && (!valid || !canPay))) return;
    setBusy(true);
    try {
      if (!intent.current) {
        const exact = `${entered! / 100n}.${String(entered! % 100n).padStart(2, "0")}`;
        intent.current = preparePaymentCommand<ConfirmedPayment>(order.id, { amount: exact });
      }
      const result = reconcile ? await intent.current.reconcile() : await intent.current.submit();
      setState(result);
      if (result.kind === "confirmed" || result.kind === "uncertain") setConfirming(false);
      if (result.kind === "confirmed") {
        finishCommand(intentId); intent.current = null;
        await onRefresh(); setState(null); setAmount("");
      } else if (result.kind === "conflict") await onRefresh();
    } finally { setBusy(false); }
  }

  return <section id="order-payment-action" aria-label="تسجيل السداد" className="order-actions__payment">
    <div className="order-detail__action-heading">
      <span className="order-detail__action-icon order-detail__action-icon--green" aria-hidden="true">✓</span>
      <div><h2>تسجيل السداد</h2><p>سجل المبلغ المستلم لهذا الطلب</p></div>
    </div>
    <dl className="order-payment__summary">
      <div><dt>إجمالي الطلب</dt><dd><SarAmount value={order.grossTotal} /></dd></div>
      <div><dt>المدفوع</dt><dd><SarAmount value={order.paidTotal} /></dd></div>
      <div className="order-payment__balance"><dt>المتبقي</dt>
        <dd><SarAmount value={order.remainingBalance} /></dd></div>
    </dl>
    {canPay && state?.kind !== "uncertain" && state?.kind !== "confirmed" &&
      <div className="order-payment__entry">
        <label htmlFor="order-payment-amount">المبلغ المستلم الآن (ر.س)</label>
        <div className="order-payment__input-row">
          <input id="order-payment-amount" type="text" inputMode="decimal" dir="ltr"
            aria-invalid={!valid} aria-describedby={!valid ? "order-payment-error" : undefined}
            value={amount} disabled={!writable || busy}
            onChange={(event) => changeAmount(event.target.value)} />
          <button type="button" className="order-payment__full-balance"
            disabled={!writable || busy}
            onClick={() => changeAmount(order.remainingBalance)}>استخدام الرصيد الكامل</button>
        </div>
        {!valid && <p id="order-payment-error" role="alert">
          المبلغ يجب أن يكون أكبر من صفر ولا يتجاوز الرصيد المتبقي.</p>}
        <div className="order-payment__actions">
          <button type="button" className="order-payment__submit"
            disabled={!writable || busy || !valid
              || state?.kind === "conflict" || state?.kind === "rejected"}
            onClick={() => setConfirming(true)}>تسجيل الدفعة</button>
        </div>
      </div>}
    {state?.kind === "uncertain" && <div className="order-payment__notice" role="alert">
      <p>{state.message} قد تكون الدفعة سُجلت بالفعل.</p>
      <button type="button" disabled={!writable || busy} onClick={() => { void run(true); }}>
        {busy ? "جارٍ التحقق…" : "التحقق من نتيجة الدفعة بالمفتاح نفسه"}</button>
    </div>}
    {state?.kind === "confirmed" && <p className="order-payment__notice" role="status">
      تم تسجيل الدفعة في النظام.</p>}
    {state && (state.kind === "conflict" || state.kind === "rejected" || state.kind === "unsubmitted")
      && <p className="order-payment__notice" role="alert">{state.message}</p>}
    {confirming && canPay && <ConfirmationDialog title="تسجيل الدفعة"
      confirmLabel="نعم، سجل الدفعة" busy={busy}
      confirmDisabled={!writable || !valid || state?.kind === "uncertain"
        || state?.kind === "conflict" || state?.kind === "rejected"}
      onCancel={() => setConfirming(false)} onConfirm={() => { void run(false); }}>
      <p>طلب رقم <OrderNumber value={order.number} />. المبلغ المستلم:
        {" "}<strong><SarAmount value={`${entered! / 100n}.${String(entered! % 100n).padStart(2, "0")}`} /></strong>.</p>
      <p>يسجل هذا الإجراء مبلغاً مستلماً خارج النظام؛ لا ينقل النظام أموالاً.</p>
    </ConfirmationDialog>}
  </section>;
}
