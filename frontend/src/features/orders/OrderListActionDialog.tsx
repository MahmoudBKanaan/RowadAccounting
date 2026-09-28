import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { prepareCommand, type CommandState } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { useDialogFocus } from "../../shared/forms/useDialogFocus";
import "../../shared/forms/fields.css";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import { DocumentRenderStatus } from "./DocumentRenderStatus";
import { orderPrintDocument } from "./orderPrintDocument";
import { QuotationPrintLink } from "./QuotationPrintLink";
import { getOrder } from "./ordersApi";

type Action = "print" | "payment";
type ConfirmedPayment = { id: string; orderId: string; receiptId: string;
  receiptNumber: string; grossAmount: string; orderVersion: number };

/** Keep printing and payment confirmation on the list, using fresh scoped order data. */
export function OrderListActionDialog({ action, orderId, onClose, onPaid }: {
  action: Action; orderId: string; onClose: () => void; onPaid: () => Promise<void>;
}) {
  const connection = useConnectionState();
  const detail = useQuery({ queryKey: ["order-detail", orderId],
    queryFn: ({ signal }) => getOrder(orderId, signal), retry: false });
  const [intent] = useState(() => action === "payment"
    ? prepareCommand<ConfirmedPayment>(`payment:${orderId}`, {
      operation: "payments.confirm",
      path: `/api/v1/orders/${encodeURIComponent(orderId)}/payment`, method: "POST",
    }) : null);
  const [command, setCommand] = useState<CommandState<ConfirmedPayment> | null>(
    intent?.state ?? null);
  const [busy, setBusy] = useState(false);
  const [operationError, setOperationError] = useState("");
  const dialogRef = useDialogFocus<HTMLElement>(onClose, busy);
  const order = !detail.isFetching && !detail.isError ? detail.data : undefined;
  const print = order ? orderPrintDocument(order) : null;
  const reconciling = command?.kind === "uncertain";
  const canSubmit = action === "payment" && connection === "online" && !busy
    && (reconciling || (order?.status === "PENDING_PAYMENT"
      && (command?.kind === "ready" || command?.kind === "unsubmitted")));

  async function confirmPayment() {
    if (!intent || !canSubmit) return;
    setBusy(true); setOperationError("");
    try {
      const result = reconciling ? await intent.reconcile() : await intent.submit();
      setCommand(result);
      if (result.kind === "confirmed") {
        await onPaid();
        onClose();
      } else if (result.kind !== "unsubmitted") {
        await detail.refetch();
      }
    } catch {
      setOperationError("تعذر تحديث القائمة بعد الإجراء. تحقق من حالة الطلب قبل المحاولة مجدداً.");
    } finally { setBusy(false); }
  }

  const title = action === "payment" ? "تأكيد السداد" : "طباعة مستند الطلب";
  const message = command && "message" in command ? command.message : "";
  return <div className="confirmation-overlay" role="presentation">
    <section ref={dialogRef} className={`confirmation-dialog orders-page__action-dialog${action === "print" ? " orders-page__action-dialog--print" : ""}`}
      role="dialog" aria-modal="true" aria-labelledby="order-list-action-title" tabIndex={-1}>
      <h2 id="order-list-action-title">{title}</h2>
      {detail.isFetching && <p role="status">جارٍ تحميل بيانات الطلب…</p>}
      {detail.isError && <div className="orders-page__action-error" role="alert">
        <p>{detail.error instanceof ApiError ? detail.error.message
          : "تعذر تحميل بيانات الطلب. تحقق من الاتصال وحاول مرة أخرى."}</p>
        <button type="button" onClick={() => { void detail.refetch(); }}>إعادة المحاولة</button>
      </div>}
      {order && <div className="confirmation-dialog__body">
        <p className="orders-page__print-summary">طلب رقم <OrderNumber value={order.number} /> — الإجمالي الشامل:
          {" "}<strong><SarAmount value={order.grossTotal} /></strong>.</p>
        {action === "print" && (print?.kind === "quotation"
          ? <QuotationPrintLink orderId={print.orderId} />
          : print
            ? <DocumentRenderStatus key={`${print.kind}:${print.documentId}`}
                kind={print.kind} documentId={print.documentId}
                documentLabel={order.status === "PARTIALLY_PAID" ? "إيصال الدفعة الجزئية" : undefined}
                writable={connection === "online"} />
            : <p role="status">المستند غير متاح حالياً. حدّث الطلب وتحقق من حالة السداد.</p>)}
        {action === "payment" && <>
          <p>سيُسجل السداد الكامل المستلم خارج النظام ويُجهز ملف الفاتورة الضريبية.
            طباعة المستندات لا تؤكد السداد.</p>
          {order.status !== "PENDING_PAYMENT" && !reconciling &&
            <p role="status">لم يعد هذا الطلب بانتظار السداد. حدّث القائمة.</p>}
          {message && <p role="alert">{message}</p>}
        </>}
      </div>}
      {action === "payment" && !order && message && <p role="alert">{message}</p>}
      {operationError && <p role="alert">{operationError}</p>}
      <div className="confirmation-dialog__actions">
        <button type="button" disabled={busy} onClick={onClose}>إغلاق</button>
        {action === "payment" && <button type="button" disabled={!canSubmit}
          onClick={() => { void confirmPayment(); }}>
          {busy ? "جارٍ التنفيذ…" : reconciling
            ? "التحقق من نتيجة السداد بالمفتاح نفسه" : "نعم، أكد السداد"}
        </button>}
      </div>
    </section>
  </div>;
}
