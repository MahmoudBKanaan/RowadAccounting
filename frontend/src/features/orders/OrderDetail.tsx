import { Link } from "react-router";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { OrderNumber, PhoneNumber, SarAmount } from "../../shared/format/identifiers";
import type { OrderDetail as Detail } from "./ordersApi";
import { useSession } from "../../app/SessionProvider";

const statusKey = { PENDING_PAYMENT: "pending_payment", PARTIALLY_PAID: "partially_paid", PAID: "paid",
  REFUNDED: "refunded" } as const;
const taskStatusAr: Record<string, string> = { CREATED: "جديدة",
  IN_PROGRESS: "قيد التنفيذ", COMPLETED: "مكتملة", FAILED: "فاشلة" };

/** Only values persisted on the order/document snapshots are rendered here. */
export function OrderDetail({ detail }: { detail: Detail }) {
  const { me } = useSession();
  const manualLines = detail.lines.some((line) => line.manualPriceUsed);
  const catalogLines = detail.lines.some((line) => !line.manualPriceUsed);
  return <>
    <header className="order-detail__hero">
      <div className="order-detail__hero-copy">
        <nav className="order-detail__breadcrumb" aria-label="مسار الطلب">
          <Link to="/orders">الطلبات</Link><span aria-hidden="true">‹</span><span>تفاصيل الطلب</span>
        </nav>
        <p className="order-detail__eyebrow">الطلب المحفوظ</p>
        <h1 id="order-detail-title">طلب رقم <OrderNumber value={detail.number} /></h1>
        <div className="order-detail__hero-meta">
          <StatusBadge status={statusKey[detail.status]} />
          <span>{detail.lines.length} {detail.lines.length === 1 ? "بند" : "بنود"}</span>
          <span>أُنشئ {formatRiyadhDateTime(detail.createdAt)}</span>
        </div>
        {me?.id === detail.createdBy && me.permissions.includes("tasks.create") &&
          <Link className="order-detail__task-link"
            to={`/tasks/new?orderId=${encodeURIComponent(detail.id)}`}>
            إنشاء مهمة من بنود هذا الطلب <span aria-hidden="true">↗</span>
          </Link>}
      </div>
      <div className="order-detail__hero-amount" aria-label="إجمالي الطلب الشامل">
        <span>الإجمالي الشامل</span>
        <strong><SarAmount value={detail.grossTotal} /></strong>
        <small>شامل ضريبة القيمة المضافة</small>
      </div>
    </header>

    <div className="order-detail__summary">
      <section className="order-detail__card order-detail__overview" aria-labelledby="order-overview-title">
        <div className="order-detail__card-heading">
          <span className="order-detail__card-mark" aria-hidden="true">01</span>
          <div><h2 id="order-overview-title">بيانات الطلب والعميل</h2>
            <p>البيانات المسجلة وقت حفظ الطلب</p></div>
        </div>
        <dl className="order-detail__facts">
          <div><dt>الحالة المالية</dt><dd><StatusBadge status={statusKey[detail.status]} /></dd></div>
          <div><dt>المدفوع</dt><dd><SarAmount value={detail.paidTotal} /></dd></div>
          <div><dt>المتبقي</dt><dd><SarAmount value={detail.remainingBalance} /></dd></div>
          <div><dt>مستند الطباعة</dt><dd>{detail.status === "PENDING_PAYMENT"
            ? "عرض سعر" : detail.status === "PARTIALLY_PAID" ? "إيصال دفعة جزئية"
              : detail.billingType === "COMPANY"
              ? "فاتورة ضريبية" : "فاتورة ضريبية مبسطة"}</dd></div>
          <div><dt>المنشئ</dt><dd>{detail.creatorName}</dd></div>
          <div><dt>تاريخ الإنشاء</dt><dd>{formatRiyadhDateTime(detail.createdAt)}</dd></div>
          <div><dt>آخر تعديل</dt><dd>{formatRiyadhDateTime(detail.updatedAt)}</dd></div>
          <div><dt>نوع المشتري</dt><dd>{detail.billingType === "COMPANY" ? "شركة" : "عميل"}</dd></div>
          <div><dt>{detail.billingType === "COMPANY" ? "الشركة" : "العميل"}</dt>
            <dd>{detail.customerName || "غير مذكور"}</dd></div>
          {detail.customerPhone && <div><dt>جوال العميل</dt><dd><PhoneNumber value={detail.customerPhone} /></dd></div>}
          {detail.buyerVatNumber && <div><dt>الرقم الضريبي للمشتري</dt><dd>{detail.buyerVatNumber}</dd></div>}
          {detail.buyerIdType && detail.buyerIdNumber && <div>
            <dt>تعريف المشتري ({detail.buyerIdType})</dt><dd>{detail.buyerIdNumber}</dd></div>}
          {detail.buyerAddress && <div><dt>عنوان المشتري</dt><dd>{detail.buyerAddress}</dd></div>}
          <div><dt>طريقة التسعير</dt><dd>{manualLines && catalogLines
            ? "حسب كل بند" : manualLines ? "سعر يدوي" : "سعر الكتالوج"}</dd></div>
          {detail.discountPercent > 0 && <div><dt>الخصم العام</dt><dd>{detail.discountPercent}٪</dd></div>}
          {detail.manualReviewRequired && <div><dt>مراجعة المدير</dt>
            <dd className="order-review-flag">{detail.reviewStatus === "ACCEPTED"
              ? "قُبل السعر اليدوي" : detail.reviewStatus === "INVESTIGATING"
                ? "تحتاج مزيداً من التحقيق" : "بانتظار مراجعة السعر اليدوي"}</dd></div>}
        </dl>
      </section>
      <section className="order-detail__card order-detail__timeline" aria-labelledby="order-timeline-title">
        <div className="order-detail__card-heading">
          <span className="order-detail__card-mark order-detail__card-mark--green" aria-hidden="true">02</span>
          <div><h2 id="order-timeline-title">الفاتورة والسداد</h2>
            <p>سجل الإجراءات المالية لهذا الطلب</p></div>
        </div>
        <div className="order-detail__events">
          <div className={`order-detail__event${detail.invoice ? " order-detail__event--done" : ""}`}>
            <span className="order-detail__event-dot" aria-hidden="true" />
            <div><strong>مستند سابق</strong>
              {detail.invoice ? <p>مستند رقم <bdi dir="ltr">{detail.invoice.number}</bdi>، صدر في
                {" "}{formatRiyadhDateTime(detail.invoice.issuedAt)}.</p>
                : <p>{detail.status === "PENDING_PAYMENT" ? "عرض السعر متاح للطباعة." : "لم يصدر مستند سابق."}</p>}</div>
          </div>
          <div className={`order-detail__event${detail.payments.length ? " order-detail__event--done" : ""}`}>
            <span className="order-detail__event-dot" aria-hidden="true" />
            <div><strong>السداد</strong>
              {detail.payments.length ? <>
                <p>المدفوع <SarAmount value={detail.paidTotal} /> من
                  {" "}<SarAmount value={detail.grossTotal} />، المتبقي
                  {" "}<SarAmount value={detail.remainingBalance} />.</p>
                <ol>{detail.payments.map((payment) => <li key={payment.id}>
                  أكد {payment.confirmedByName} استلام <SarAmount value={payment.grossAmount} /> في
                  {" "}{formatRiyadhDateTime(payment.paidAt)}
                  {payment.receiptNumber && <> — مستند <bdi dir="ltr">{payment.receiptNumber}</bdi></>}.
                </li>)}</ol>
                {detail.status === "PAID" && <p>الفاتورة الكاملة رقم
                  {" "}<bdi dir="ltr">TI-{detail.number}</bdi> متاحة للطباعة.</p>}
              </> : <p>لم يُسجل سداد لهذا الطلب بعد.</p>}</div>
          </div>
          {detail.refund && <div className="order-detail__event order-detail__event--refund" role="note">
            <span className="order-detail__event-dot" aria-hidden="true" />
            <div><strong>مسترد</strong>
              <p>أكد {detail.refund.confirmedByName} الاسترداد الكامل بمبلغ
                {" "}<SarAmount value={detail.refund.grossAmount} /> في
                {" "}{formatRiyadhDateTime(detail.refund.refundedAt)}.</p>
              {detail.refund.note && <p>ملاحظة الاسترداد: {detail.refund.note}</p>}</div>
          </div>}
        </div>
      </section>
    </div>

    <section className="order-detail__lines" aria-labelledby="order-lines-title">
      <div className="order-detail__section-heading">
        <div><p className="order-detail__eyebrow">تفاصيل البنود</p>
          <h2 id="order-lines-title">البنود المحفوظة</h2></div>
        <span className="order-detail__count">{detail.lines.length} {detail.lines.length === 1 ? "بند" : "بنود"}</span>
      </div>
      <div className="order-detail__line-layout">
        <ol className="order-detail__line-list">{detail.lines.map((line) => <li key={line.id}
          className="order-detail__line-card">
          <div className="order-detail__line-heading">
            <span className="order-detail__line-index" aria-label={`البند ${line.position}`}>
              {line.position}</span>
            <div className="order-detail__line-title"><h3>{line.nameAr}</h3>
              <p>{line.categoryNameAr} <span aria-hidden="true">·</span>
                {" "}{line.kind === "PRODUCT" ? "منتج" : "خدمة"}</p></div>
            <strong className="order-detail__line-total"><SarAmount value={line.grossAfterDiscount} /></strong>
          </div>
          <div className="order-detail__line-details">
            <div><span>الكمية</span><strong><bdi dir="ltr">{line.quantity}</bdi> {line.unit}</strong></div>
            <div><span>سعر الكتالوج المرجعي وقت الحفظ</span>
              <strong><SarAmount value={line.catalogUnitGross} /></strong></div>
            <div><span>سعر الوحدة المطبق</span>
              <strong><SarAmount value={line.appliedUnitGross} /></strong></div>
            {line.lengthCm && <div><span>المقاس</span><strong>العدد: {line.itemCount}؛ الطول: {line.lengthCm} سم
              {line.widthCm && <>؛ العرض: {line.widthCm} سم</>}</strong></div>}
            {!line.lengthCm && line.itemCount > 1 && <div><span>عدد القطع</span>
              <strong>{line.itemCount}</strong></div>}
            {line.selectedOptionLabels && <div className="order-detail__line-detail-wide">
              <span>المواصفات</span><strong>{line.selectedOptionLabels}</strong></div>}
            {line.lineDiscountPercent > 0 && <div><span>خصم البند المختار</span>
              <strong>{line.lineDiscountPercent}٪</strong></div>}
            {Math.max(line.lineDiscountPercent, detail.discountPercent) > 0 &&
              <div><span>الخصم المطبق</span>
                <strong>{Math.max(line.lineDiscountPercent, detail.discountPercent)}٪</strong></div>}
            {line.note && <div className="order-detail__line-detail-wide"><span>ملاحظة</span>
              <strong>{line.note}</strong></div>}
          </div>
          {line.manualPriceUsed && <p className="order-detail__review-chip order-review-flag">
            سعر يدوي — {detail.reviewStatus === "ACCEPTED" ? "مقبول" :
              detail.reviewStatus === "INVESTIGATING" ? "قيد التحقيق" : "بانتظار المراجعة"}</p>}
          <div className="order-detail__line-foot">
            <p>{line.taskId ? <>مهمة الإنتاج: <Link to={`/tasks/${line.taskId}`}>
              <bdi dir="ltr">{line.taskDisplayNumber}</bdi></Link>
              {line.taskStatus && <> ({taskStatusAr[line.taskStatus] ?? line.taskStatus})</>}</>
              : "لم يُربط هذا البند بمهمة إنتاج بعد."}</p>
            <dl><div><dt>قبل الخصم</dt><dd><SarAmount value={line.grossBeforeDiscount} /></dd></div>
              <div><dt>الخصم المطبق</dt><dd><SarAmount value={line.discountAmount} /></dd></div>
              <div><dt>الصافي</dt><dd><SarAmount value={line.netAmount} /></dd></div>
              <div><dt>الضريبة</dt><dd><SarAmount value={line.vatAmount} /></dd></div>
              <div><dt>إجمالي البند</dt><dd><SarAmount value={line.grossAfterDiscount} /></dd></div></dl>
          </div>
        </li>)}</ol>
        <aside className="order-detail__total-card" aria-label="ملخص المبالغ">
          <p className="order-detail__eyebrow">ملخص التسعير</p>
          <h3>إجمالي الطلب</h3>
          <dl className="order-detail__totals">
            <div><dt>قبل الخصم</dt><dd><SarAmount value={detail.totalBeforeDiscount} /></dd></div>
            <div><dt>الخصم</dt><dd><SarAmount value={detail.discountAmount} /></dd></div>
            <div><dt>الصافي</dt><dd><SarAmount value={detail.netAmount} /></dd></div>
            <div><dt>ضريبة القيمة المضافة</dt><dd><SarAmount value={detail.vatAmount} /></dd></div>
            <div><dt>الإجمالي الشامل</dt><dd><SarAmount value={detail.grossTotal} /></dd></div>
          </dl>
        </aside>
      </div>
    </section>
  </>;
}
