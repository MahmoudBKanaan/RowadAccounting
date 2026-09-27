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
  const readOnly = !locked && !canEdit && !canDelete;
  return <section id="order-manage-action" className="order-actions" aria-labelledby="order-manage-title">
    <div className="order-actions__header">
      <div className="order-detail__action-heading">
        <span className="order-actions__icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8"
            strokeLinecap="round" strokeLinejoin="round">
            <path d="M12 3.5 4.5 7v5.1c0 4.1 2.6 7.2 7.5 8.4 4.9-1.2 7.5-4.3 7.5-8.4V7L12 3.5Z" />
            <path d="m9.3 12 1.8 1.8 3.7-3.7" />
          </svg>
        </span>
        <div><h2 id="order-manage-title">إدارة الطلب</h2>
          <p>الإجراءات المتاحة بحسب حالة الطلب وصلاحياتك</p></div>
      </div>
      <span className={`order-actions__state${locked || readOnly ? " order-actions__state--muted" : ""}`}>
        {locked ? "الطلب مقفل" : readOnly ? "للعرض فقط" : "متاح للإدارة"}
      </span>
    </div>
    <div className="order-actions__content">
      {locked && <div className="order-actions__locked" role="note">
        <span className="order-actions__notice-icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8"
            strokeLinecap="round" strokeLinejoin="round">
            <rect x="5" y="10" width="14" height="11" rx="2" />
            <path d="M8 10V7a4 4 0 0 1 8 0v3" />
          </svg>
        </span>
        <div><strong>{ar.messages.lockedOrder}</strong>
          {order.invoiceIssued && order.status === "PENDING_PAYMENT" &&
            <p>هذا الطلب مرتبط بمستند سابق؛ لا يمكن تعديل بياناته أو حذفه.</p>}</div>
      </div>}
      {readOnly && <div className="order-actions__readonly" role="note">
        <span className="order-actions__notice-icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8"
            strokeLinecap="round" strokeLinejoin="round">
            <path d="M2.5 12s3.4-6 9.5-6 9.5 6 9.5 6-3.4 6-9.5 6-9.5-6-9.5-6Z" />
            <circle cx="12" cy="12" r="2.5" />
          </svg>
        </span>
        <p>هذا الطلب متاح لك للعرض فقط. لا تمنح صلاحية الاطلاع حق تعديل طلب أنشأه شخص آخر.</p>
      </div>}
      {(canEdit || canDelete || uncertainDelete) && <div className="order-detail__actions">
        <div className="order-actions__action-copy">
          <strong>{uncertainDelete ? "التحقق من الطلب" : "إجراءات المسودة"}</strong>
          <span>{uncertainDelete ? "تحقق من حالة الطلب قبل إجراء تغييرات أخرى."
            : canEdit && canDelete ? "يمكن تحديث بيانات الطلب أو حذفه قبل تأكيد السداد."
              : canEdit ? "يمكن تحديث بيانات الطلب قبل تأكيد السداد."
                : "يمكن حذف الطلب قبل تأكيد السداد."}</span>
        </div>
        {canEdit && <Link to={`/orders/${encodeURIComponent(order.id)}/edit`}>
          تعديل الطلب</Link>}
        {canDelete && <button type="button" className="order-detail__delete"
          disabled={!writable || uncertainDelete} onClick={onDelete}>حذف الطلب نهائياً</button>}
        {uncertainDelete && <button type="button" onClick={onRefresh}>
          التحقق من حالة الطلب</button>}
      </div>}
      {order.status === "PENDING_PAYMENT" &&
        <p className="order-actions__hint">يمكن طباعة عرض السعر من بيانات الطلب المحفوظة قبل تأكيد السداد.</p>}
    </div>
  </section>;
}
