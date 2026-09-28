import { useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { hasGrant } from "../../app/session";
import { ApiError } from "../../shared/api/client";
import { CommandIntent, type CommandState } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { TextAreaField } from "../../shared/forms/Fields";
import { useDialogFocus } from "../../shared/forms/useDialogFocus";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import { getOrder } from "./ordersApi";

type ConfirmedRefund = { id: string; orderId: string; paymentId: string;
  grossAmount: string; orderVersion: number };

/** Confirm a full refund in place while checking the current order and operator. */
export function OrderListRefundDialog({ orderId, onClose, onRefunded }: {
  orderId: string; onClose: () => void; onRefunded: () => Promise<void>;
}) {
  const { me } = useSession();
  const connection = useConnectionState();
  const detail = useQuery({ queryKey: ["order-detail", orderId],
    queryFn: ({ signal }) => getOrder(orderId, signal), retry: false });
  const [note, setNote] = useState("");
  const [state, setState] = useState<CommandState<ConfirmedRefund> | null>(null);
  const [busy, setBusy] = useState(false);
  const [operationError, setOperationError] = useState("");
  const intent = useRef<CommandIntent<ConfirmedRefund> | null>(null);
  const uncertain = state?.kind === "uncertain";
  const canClose = !busy && !uncertain;
  const dialogRef = useDialogFocus<HTMLElement>(canClose ? onClose : undefined, busy);
  const order = !detail.isFetching && !detail.isError ? detail.data : undefined;
  const authorized = Boolean(me?.protectedManager && hasGrant(me, "refunds.confirm"));
  const canSubmit = authorized && connection === "online" && !busy
    && (uncertain || (order?.status === "PAID"
      && (state === null || state.kind === "ready" || state.kind === "unsubmitted")));

  function changeNote(value: string) {
    setNote(value);
    if (state?.kind === "unsubmitted") {
      intent.current = null;
      setState(null);
    }
  }

  async function confirmRefund() {
    if (!canSubmit) return;
    if (!intent.current) {
      if (uncertain) return;
      intent.current = new CommandIntent<ConfirmedRefund>({ operation: "refunds.confirm",
        path: `/api/v1/orders/${encodeURIComponent(orderId)}/refund`, method: "POST",
        body: { note: note.trim() || null } });
    }
    setBusy(true); setOperationError("");
    try {
      const result = uncertain ? await intent.current.reconcile() : await intent.current.submit();
      setState(result);
      if (result.kind === "confirmed") {
        await onRefunded();
        onClose();
      } else if (result.kind !== "unsubmitted") {
        await detail.refetch();
      }
    } catch {
      setOperationError("تعذر تحديث القائمة بعد الإجراء. تحقق من حالة الطلب قبل المحاولة مجدداً.");
    } finally { setBusy(false); }
  }

  const message = state && "message" in state ? state.message : "";
  return <div className="confirmation-overlay" role="presentation">
    <section ref={dialogRef} className="confirmation-dialog orders-page__action-dialog"
      role="dialog" aria-modal="true" aria-labelledby="order-list-refund-title" tabIndex={-1}>
      <h2 id="order-list-refund-title">تأكيد الاسترداد الكامل</h2>
      {detail.isFetching && <p role="status">جارٍ تحميل بيانات الطلب…</p>}
      {detail.isError && <div className="orders-page__action-error" role="alert">
        <p>{detail.error instanceof ApiError ? detail.error.message
          : "تعذر تحميل بيانات الطلب. تحقق من الاتصال وحاول مرة أخرى."}</p>
        <button type="button" onClick={() => { void detail.refetch(); }}>إعادة المحاولة</button>
      </div>}
      {order && <div className="confirmation-dialog__body">
        <p>طلب رقم <OrderNumber value={order.number} />. إجمالي المبلغ المسدد للاسترداد:
          {" "}<strong><SarAmount value={order.paidTotal} /></strong>.</p>
        <p>يسجل هذا الإجراء استرداد المبلغ كاملاً بعد تنفيذه خارج النظام. سيبقى الطلب
          والإيصال والفاتورة محفوظين، ولا توجد عملية عكس للاسترداد هنا.</p>
        {order.status !== "PAID" && !uncertain &&
          <p role="status">لم يعد هذا الطلب في حالة مدفوع. حدّث القائمة.</p>}
        <TextAreaField label="ملاحظة الاسترداد" optional value={note}
          onChange={changeNote} maxLength={1000}
          disabled={busy || uncertain || state?.kind === "confirmed"
            || state?.kind === "conflict" || state?.kind === "rejected"} />
      </div>}
      {message && <p role="alert">{message}</p>}
      {operationError && <p role="alert">{operationError}</p>}
      <div className="confirmation-dialog__actions">
        <button type="button" disabled={!canClose} onClick={onClose}>إغلاق</button>
        <button type="button" className="confirmation-dialog__danger"
          disabled={!canSubmit} onClick={() => { void confirmRefund(); }}>
          {busy ? "جارٍ التنفيذ…" : uncertain
            ? "التحقق من نتيجة الاسترداد بالمفتاح نفسه" : "نعم، أكد الاسترداد"}
        </button>
      </div>
    </section>
  </div>;
}
