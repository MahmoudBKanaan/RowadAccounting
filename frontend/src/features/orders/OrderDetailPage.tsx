import { useEffect, useState } from "react";
import { Link, useLocation, useParams } from "react-router";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { uncertainMutationFailure, findCommand } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { OrderNumber } from "../../shared/format/identifiers";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { deleteEligibleOrder, getOrderForDelete } from "./orderDeleteApi";
import { OrderActionBar } from "./OrderActionBar";
import { OrderDetail } from "./OrderDetail";
import { DocumentRenderStatus } from "./DocumentRenderStatus";
import { PaymentActions } from "./PaymentActions";
import { orderPrintDocument } from "./orderPrintDocument";
import { QuotationPrintLink } from "./QuotationPrintLink";
import { RefundDialog } from "./RefundDialog";
import { useSession } from "../../app/SessionProvider";
import "./orders.css";

/** Saved, server-scoped order values and eligible draft actions. */
export function OrderDetailPage() {
  const { id } = useParams();
  const { hash } = useLocation();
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

  useEffect(() => {
    const target = hash.slice(1);
    if (!order.data || ![
      "order-manage-action", "order-payment-action",
      "order-refund-action", "order-document-action",
    ].includes(target)) return;
    const frame = requestAnimationFrame(() => document.getElementById(target)?.scrollIntoView({ block: "start" }));
    return () => cancelAnimationFrame(frame);
  }, [hash, order.data]);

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
  const printDocument = canPrint ? orderPrintDocument(detail) : null;
  async function refreshAfterPayment() {
    await order.refetch();
    await cache.invalidateQueries({ queryKey: ["orders"] });
    await cache.invalidateQueries({ queryKey: ["payment-tracking"] });
    await cache.invalidateQueries({ queryKey: ["partial-orders"] });
    await cache.invalidateQueries({ queryKey: ["task-eligible-orders"] });
    await cache.invalidateQueries({ queryKey: ["task-order-items", detail.id] });
  }

  const canConfirmPayment = Boolean(me?.permissions.includes("payments.confirm")
    && (detail.status === "PENDING_PAYMENT" || detail.status === "PARTIALLY_PAID"
      || ["sending", "uncertain"].includes(findCommand(`payment:${detail.id}`)?.state.kind ?? "")));
  const canConfirmRefund = Boolean(me?.protectedManager
    && me.permissions.includes("refunds.confirm") && detail.status === "PAID");

  return <section className="order-detail" aria-labelledby="order-detail-title">
    {recoverableReadFailure && <div role="alert">
      <p>تعذر تحديث الطلب. البيانات المعروضة هي آخر نسخة محفوظة في هذه الصفحة؛
        تحقق من النتيجة عند عودة الاتصال.</p>
      <button type="button" onClick={() => { void order.refetch(); }}>تحديث</button>
    </div>}
    <OrderDetail detail={detail} />
    {canConfirmPayment && <PaymentActions key={`payment:${detail.id}`} order={detail}
      writable={connection === "online" && !order.isError} onRefresh={refreshAfterPayment} />}
    {canConfirmRefund && <RefundDialog key={`refund:${detail.id}`} order={detail}
      writable={connection === "online" && !order.isError} onRefresh={refreshAfterPayment} />}
    {printDocument && <div id="order-document-action"
      className={`order-detail__document-card${printDocument.kind === "quotation"
        ? " order-detail__document-card--quotation" : ""}`}>
      {printDocument.kind === "quotation"
        ? <>
          <div className="order-detail__action-heading">
            <span className="order-detail__action-icon order-detail__action-icon--green"
              aria-hidden="true">▣</span>
            <div><h2>عرض السعر</h2><p>نسخة قابلة للطباعة من بيانات الطلب المحفوظة</p></div>
          </div>
          <QuotationPrintLink orderId={printDocument.orderId} />
        </>
        : <DocumentRenderStatus key={`${printDocument.kind}:${printDocument.documentId}`}
            kind={printDocument.kind} documentId={printDocument.documentId}
            documentLabel={detail.status === "PARTIALLY_PAID" ? "إيصال الدفعة الجزئية" : undefined}
            writable={connection === "online" && !order.isError} />}</div>}
    {canPrint && detail.payments.length > 1 && detail.payments.slice(0, -1).map((payment) =>
      payment.receiptId && <div className="order-detail__document-card" key={payment.id}>
        <DocumentRenderStatus kind="receipts" documentId={payment.receiptId}
          documentLabel={`إيصال الدفعة ${payment.receiptNumber ?? "الجزئية"}`}
          writable={connection === "online" && !order.isError} />
      </div>)}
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
