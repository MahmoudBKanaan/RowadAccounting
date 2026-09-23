import { Link } from "react-router";
import { ar } from "../../shared/i18n/ar";
import type { OrderDetail } from "./ordersApi";

/** Commercial draft actions; financial commands live in their guarded controls. */
export function OrderActionBar({ order, writable, uncertainDelete, onDelete, onRefresh }:
  { order: OrderDetail; writable: boolean; uncertainDelete: boolean;
    onDelete: () => void; onRefresh: () => void }) {
  const edit = order.availableActions.find((action) => action.name === "UPDATE");
  const remove = order.availableActions.find((action) => action.name === "DELETE");
  const locked = order.status !== "PENDING_PAYMENT" || order.invoiceIssued;
  const canEdit = !locked && edit?.permitted === true;
  const canDelete = !locked && remove?.permitted === true;
  return <section className="order-actions" aria-label="إجراءات الطلب">
    {locked && <div className="order-actions__locked" role="note">
      <strong>{ar.messages.lockedOrder}</strong>
      {order.invoiceIssued && order.status === "PENDING_PAYMENT" &&
        <p>إصدار الفاتورة يقفل الطلب غير المسدد نهائياً في هذه النسخة؛ لا يمكن تعديل بياناته أو حذفه.</p>}
    </div>}
    {!locked && !canEdit && !canDelete && <p className="order-actions__readonly">
      هذا الطلب متاح لك للعرض فقط. لا تمنح صلاحية الاطلاع حق تعديل طلب أنشأه شخص آخر.
    </p>}
    <div className="order-detail__actions">
      {canEdit && <Link to={`/orders/${encodeURIComponent(order.id)}/edit`}>
        تعديل الطلب</Link>}
      {canDelete && <button type="button" className="order-detail__delete"
        disabled={!writable || uncertainDelete} onClick={onDelete}>حذف الطلب نهائياً</button>}
      {uncertainDelete && <button type="button" onClick={onRefresh}>
        التحقق من حالة الطلب</button>}
    </div>
    {!order.invoiceIssued && <p>لم تصدر فاتورة لهذا الطلب؛ تظهر طباعة الفاتورة بعد إصدارها وتجهيز ملفها.</p>}
  </section>;
}
