import { useState } from "react";
import { Link, useParams } from "react-router";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { OrderNumber } from "../../shared/format/identifiers";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { deleteEligibleOrder, getOrderForDelete } from "./orderDeleteApi";
import { OrderActionBar } from "./OrderActionBar";
import { OrderDetail } from "./OrderDetail";
import { DocumentRenderStatus } from "./DocumentRenderStatus";
import { InvoiceActions } from "./InvoiceActions";
import { PaymentActions } from "./PaymentActions";
import { RefundDialog } from "./RefundDialog";
import { useSession } from "../../app/SessionProvider";
import "./orders.css";

/** Saved, server-scoped order values and eligible draft actions. */
export function OrderDetailPage() {
  const { id } = useParams();
  const cache = useQueryClient();
  const connection = useConnectionState();
  const { me } = useSession();
  const order = useQuery({ queryKey: ["order-detail", id],
    queryFn: ({ signal }) => getOrderForDelete(id!, signal), enabled: Boolean(id), retry: false });
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [uncertain, setUncertain] = useState(false);
  const [deleted, setDeleted] = useState(false);

  if (deleted) return <section className="order-detail" role="status">
    <h1>حُذف الطلب نهائياً</h1>
    <p>لن يُعاد استخدام رقم الطلب المحذوف.</p>
    <Link to="/orders">العودة إلى الطلبات</Link>
  </section>;
  if (order.isPending) return <section className="order-detail" role="status">جارٍ تحميل الطلب…</section>;
  const recoverableReadFailure = order.isError && Boolean(order.data)
    && (!(order.error instanceof ApiError) || order.error.status >= 500);
  if (order.isError && !recoverableReadFailure) return <section className="order-detail" role="alert">
    <h1>تعذر عرض الطلب</h1>
    <p>{order.error instanceof ApiError && order.error.status === 404
      ? "لم يعد الطلب متاحاً. قد يكون حُذف أو تغيرت صلاحية الوصول إليه."
      : order.error instanceof ApiError ? order.error.message : "تعذر تحميل الطلب من الخادم المحلي."}</p>
    <button type="button" onClick={() => { void order.refetch(); }}>تحديث</button>
  </section>;

  const detail = order.data!;
  const deleteAction = detail.availableActions.find((action) => action.name === "DELETE");
  const eligible = deleteAction?.permitted === true && detail.status === "PENDING_PAYMENT"
    && !detail.invoiceIssued;

  async function confirmDelete() {
    if (!eligible || busy || uncertain || connection !== "online") return;
    setBusy(true); setError("");
    try {
      await deleteEligibleOrder(detail);
      setConfirming(false); setDeleted(true);
      await cache.invalidateQueries({ queryKey: ["orders"] });
      cache.removeQueries({ queryKey: ["order-detail", id] });
    } catch (failure) {
      if (uncertainMutationFailure(failure)) {
        setUncertain(true);
        setError("قد يكون الحذف قد تم رغم فقد الرد. لا تعِد إرساله؛ تحقق من حالة الطلب أولاً.");
      } else if (failure instanceof ApiError && failure.status === 409) {
        setError("تغير الطلب قبل الحذف. حدّث الصفحة لمراجعة حالته ونسخته.");
      } else {
        setError(failure instanceof Error ? failure.message : "تعذر حذف الطلب.");
      }
    } finally { setBusy(false); }
  }

  async function refresh() {
    setConfirming(false); setError(""); setUncertain(false);
    await order.refetch();
  }

  const canPrint = Boolean(me && (me.permissions.includes("documents.print.all")
    || (me.permissions.includes("documents.print.own") && me.id === detail.createdBy)));
  const canIssue = Boolean(me && (me.permissions.includes("invoices.issue.all")
    || (me.permissions.includes("invoices.issue.own") && me.id === detail.createdBy))
    && detail.status !== "REFUNDED");

  async function refreshAfterIssue() {
    await order.refetch();
    await cache.invalidateQueries({ queryKey: ["orders"] });
  }

  const canConfirmPayment = Boolean(me?.permissions.includes("payments.confirm")
    && detail.status === "PENDING_PAYMENT");
  const canConfirmRefund = Boolean(me?.protectedManager
    && me.permissions.includes("refunds.confirm") && detail.status === "PAID");

  return <section className="order-detail" aria-labelledby="order-detail-title">
    {recoverableReadFailure && <div role="alert">
      <p>تعذر تحديث الطلب. البيانات المعروضة هي آخر نسخة محفوظة في هذه الصفحة؛
        تحقق من النتيجة عند عودة الاتصال.</p>
      <button type="button" onClick={() => { void order.refetch(); }}>تحديث</button>
    </div>}
    <OrderDetail detail={detail} />
    {canIssue && <InvoiceActions key={detail.id} order={detail} canIssue={canIssue}
      writable={connection === "online" && !order.isError} onRefresh={refreshAfterIssue} />}
    {canConfirmPayment && <PaymentActions key={`payment:${detail.id}`} order={detail}
      writable={connection === "online" && !order.isError} onRefresh={refreshAfterIssue} />}
    {canConfirmRefund && <RefundDialog key={`refund:${detail.id}`} order={detail}
      writable={connection === "online" && !order.isError} onRefresh={refreshAfterIssue} />}
    {canPrint && detail.invoice && <DocumentRenderStatus kind="invoices"
      documentId={detail.invoice.id} writable={connection === "online" && !order.isError} />}
    {canPrint && detail.payment?.receiptId && <DocumentRenderStatus kind="receipts"
      documentId={detail.payment.receiptId} writable={connection === "online" && !order.isError} />}
    <OrderActionBar order={detail} writable={connection === "online" && !order.isError}
      uncertainDelete={uncertain} onDelete={() => setConfirming(true)}
      onRefresh={() => { void refresh(); }} />
    {confirming && <ConfirmationDialog title="تأكيد الحذف النهائي للطلب"
      confirmLabel="نعم، احذف الطلب نهائياً" destructive busy={busy}
      confirmDisabled={!eligible || uncertain || connection !== "online"}
      error={error} onCancel={() => { setConfirming(false); setError(""); }}
      onConfirm={() => { void confirmDelete(); }}>
      <p>سيُحذف الطلب رقم <OrderNumber value={detail.number} /> وجميع بنوده نهائياً.
        لا يمكن التراجع عن هذا الإجراء، ولن يُعاد استخدام رقمه.</p>
    </ConfirmationDialog>}
  </section>;
}
