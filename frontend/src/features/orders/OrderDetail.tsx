import { Link } from "react-router";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { OrderNumber, PhoneNumber, SarAmount } from "../../shared/format/identifiers";
import type { OrderDetail as Detail } from "./ordersApi";

const statusKey = { PENDING_PAYMENT: "pending_payment", PAID: "paid",
  REFUNDED: "refunded" } as const;

/** Only values persisted on the order/document snapshots are rendered here. */
export function OrderDetail({ detail }: { detail: Detail }) {
  return <>
    <nav aria-label="مسار الطلب"><Link to="/orders">الطلبات</Link> / تفاصيل الطلب</nav>
    <p className="eyebrow">تفاصيل الطلب</p>
    <h1 id="order-detail-title">طلب رقم <OrderNumber value={detail.number} /></h1>
    <div className="order-detail__summary">
      <dl className="order-detail__facts">
        <div><dt>الحالة المالية</dt><dd><StatusBadge status={statusKey[detail.status]} /></dd></div>
        <div><dt>حالة الفاتورة</dt><dd>{detail.invoiceIssued ? "صدرت الفاتورة" : "لم تصدر الفاتورة"}</dd></div>
        <div><dt>المنشئ</dt><dd>{detail.creatorName}</dd></div>
        <div><dt>تاريخ الإنشاء</dt><dd>{formatRiyadhDateTime(detail.createdAt)}</dd></div>
        <div><dt>آخر تعديل</dt><dd>{formatRiyadhDateTime(detail.updatedAt)}</dd></div>
        <div><dt>العميل</dt><dd>{detail.customerName || "غير مذكور"}</dd></div>
        {detail.customerPhone && <div><dt>جوال العميل</dt><dd><PhoneNumber value={detail.customerPhone} /></dd></div>}
        {detail.buyerVatNumber && <div><dt>الرقم الضريبي للمشتري</dt><dd>{detail.buyerVatNumber}</dd></div>}
        {detail.buyerAddress && <div><dt>عنوان المشتري</dt><dd>{detail.buyerAddress}</dd></div>}
        <div><dt>طريقة التسعير</dt><dd>{detail.pricingMode === "CATALOG" ? "سعر الكتالوج" : "سعر يدوي"}</dd></div>
        <div><dt>الخصم</dt><dd>{detail.discountPercent}٪</dd></div>
      </dl>
      {detail.invoice && <p>فاتورة رقم <bdi dir="ltr">{detail.invoice.number}</bdi>، صدرت في
        {" "}{formatRiyadhDateTime(detail.invoice.issuedAt)}.</p>}
      {detail.payment && <p>أكد {detail.payment.confirmedByName} السداد الكامل بمبلغ
        {" "}<SarAmount value={detail.payment.grossAmount} /> في
        {" "}{formatRiyadhDateTime(detail.payment.paidAt)}.
        {detail.payment.receiptNumber && <> سند قبض رقم
          {" "}<bdi dir="ltr">{detail.payment.receiptNumber}</bdi>.</>}</p>}
      {detail.refund && <div className="order-actions__locked" role="note">
        <strong>مسترد</strong>
        <p>أكد {detail.refund.confirmedByName} الاسترداد الكامل بمبلغ
          {" "}<SarAmount value={detail.refund.grossAmount} /> في
          {" "}{formatRiyadhDateTime(detail.refund.refundedAt)}.</p>
        {detail.refund.note && <p>ملاحظة الاسترداد: {detail.refund.note}</p>}
      </div>}
    </div>
    <section className="order-detail__lines" aria-labelledby="order-lines-title">
      <h2 id="order-lines-title">البنود المحفوظة</h2>
      <ol>{detail.lines.map((line) => <li key={line.id}>
        <strong>{line.nameAr}</strong> — {line.categoryNameAr}؛
        {" "}{line.kind === "PRODUCT" ? "منتج" : "خدمة"}
        <p>الكمية: <bdi dir="ltr">{line.quantity}</bdi> {line.unit}.
          سعر الكتالوج المرجعي وقت الحفظ: <SarAmount value={line.catalogUnitGross} />؛
          سعر الوحدة المطبق: <SarAmount value={line.appliedUnitGross} />.</p>
        {line.note && <p>ملاحظة: {line.note}</p>}
        <p>قبل الخصم: <SarAmount value={line.grossBeforeDiscount} />؛
          خصم البند: <SarAmount value={line.discountAmount} />؛
          الصافي: <SarAmount value={line.netAmount} />؛
          الضريبة: <SarAmount value={line.vatAmount} />؛
          إجمالي البند: <SarAmount value={line.grossAfterDiscount} />.</p>
      </li>)}</ol>
      <dl className="order-detail__totals">
        <div><dt>قبل الخصم</dt><dd><SarAmount value={detail.totalBeforeDiscount} /></dd></div>
        <div><dt>الخصم</dt><dd><SarAmount value={detail.discountAmount} /></dd></div>
        <div><dt>الصافي</dt><dd><SarAmount value={detail.netAmount} /></dd></div>
        <div><dt>ضريبة القيمة المضافة</dt><dd><SarAmount value={detail.vatAmount} /></dd></div>
        <div><dt>الإجمالي الشامل</dt><dd><SarAmount value={detail.grossTotal} /></dd></div>
      </dl>
    </section>
  </>;
}
