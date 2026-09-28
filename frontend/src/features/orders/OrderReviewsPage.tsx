import { useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { ApiError } from "../../shared/api/client";
import { uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import { decideOrderReview, getOrderReview, listOrderReviews,
  type ReviewFilter, type ReviewStatus } from "./reviewApi";
import "./order-reviews.css";

const filters: { value: ReviewFilter; label: string }[] = [
  { value: "OPEN", label: "تحتاج قراراً" },
  { value: "PENDING", label: "جديدة" },
  { value: "INVESTIGATING", label: "قيد التحقيق" },
  { value: "ACCEPTED", label: "مقبولة" },
  { value: "ALL", label: "جميع المراجعات" },
];
const statusLabel: Record<ReviewStatus, string> = {
  PENDING: "بانتظار المراجعة", INVESTIGATING: "تحتاج مزيداً من التحقيق",
  ACCEPTED: "قُبل السعر اليدوي",
};
const historyLabel = { ACCEPT: "قبول السعر", INVESTIGATE: "إحالة لمزيد من التحقيق",
  RESET: "إعادة المراجعة بعد تعديل الطلب" } as const;

export function OrderReviewsPage() {
  const { me } = useSession();
  const connection = useConnectionState();
  const cache = useQueryClient();
  const [filter, setFilter] = useState<ReviewFilter>("OPEN");
  const [page, setPage] = useState(0);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [uncertain, setUncertain] = useState(false);
  const [stale, setStale] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const reviews = useQuery({ queryKey: ["order-reviews", me?.id, filter, page],
    queryFn: ({ signal }) => listOrderReviews(filter, page, 20, signal),
    enabled: Boolean(me), retry: false });
  const detail = useQuery({ queryKey: ["order-review-detail", me?.id, selectedId],
    queryFn: ({ signal }) => getOrderReview(selectedId!, signal),
    enabled: Boolean(me && selectedId), retry: false });

  function select(id: string) {
    if (busy) return;
    setSelectedId(id); setNote(""); setError(""); setNotice("");
    setUncertain(false); setStale(false);
  }

  async function decide(action: "ACCEPT" | "INVESTIGATE") {
    const current = detail.data;
    if (!current || busy || uncertain || stale || connection !== "online") return;
    if (action === "INVESTIGATE" && !note.trim()) {
      setError("اكتب سبب إحالة الطلب لمزيد من التحقيق."); return;
    }
    setBusy(true); setError(""); setNotice("");
    try {
      const updated = await decideOrderReview(current.order.id,
        current.order.reviewVersion, action, note);
      cache.setQueryData(["order-review-detail", me?.id, current.order.id], updated);
      setNote("");
      setNotice(action === "ACCEPT" ? "قُبل السعر اليدوي وسُجل القرار."
        : "أُعيد وضع علامة التحقيق وسُجل السبب.");
      await Promise.allSettled([
        cache.invalidateQueries({ queryKey: ["order-reviews", me?.id] }),
        cache.invalidateQueries({ queryKey: ["orders"] }),
        cache.invalidateQueries({ queryKey: ["order-detail", current.order.id] }),
      ]);
    } catch (failure) {
      if (uncertainMutationFailure(failure)) {
        setUncertain(true);
        setError("قد يكون القرار حُفظ رغم فقد الرد. حدّث المراجعة قبل إرسال قرار آخر.");
      } else if (failure instanceof ApiError && failure.status === 409) {
        setStale(true);
        const refreshed = await detail.refetch();
        await reviews.refetch();
        if (!refreshed.isError) {
          setStale(false);
          setError("تغيرت الأسعار أو نتيجة المراجعة. حُدثت التفاصيل؛ راجعها قبل اتخاذ قرار جديد.");
        } else {
          setError("تغيرت المراجعة، وتعذر تحديث تفاصيلها. أعد المحاولة عند عودة الاتصال.");
        }
      } else {
        setError(failure instanceof Error ? failure.message : "تعذر حفظ قرار المراجعة.");
      }
    } finally { setBusy(false); }
  }

  async function refresh() {
    const [queue, current] = await Promise.all([reviews.refetch(),
      selectedId ? detail.refetch() : Promise.resolve(null)]);
    if (queue.isError || current?.isError) {
      setError("تعذر تحديث تفاصيل المراجعة. حاول مرة أخرى قبل اتخاذ قرار.");
      return;
    }
    setError(""); setStale(false); setNotice("");
    if (uncertain) {
      setNotice("حُدثت التفاصيل. راجع سجل القرارات للتأكد من نتيجة الإرسال السابق.");
    }
    setUncertain(false);
  }

  return <section className="order-reviews" aria-labelledby="order-reviews-title">
    <header className="order-reviews__hero">
      <div><p className="eyebrow">مراجعة الأسعار اليدوية</p>
        <h1 id="order-reviews-title">مراجعة الطلبات</h1>
        <p>افحص الأسعار التي أُدخلت يدوياً، ثم اقبلها أو اطلب مزيداً من التحقيق.
          تبقى إجراءات الفاتورة والسداد والإنتاج متاحة وفق صلاحياتها المعتادة.</p></div>
      <span className="order-reviews__hero-mark" aria-hidden="true">✓</span>
    </header>

    <div className="order-reviews__layout">
      <section className="order-reviews__list-card" aria-labelledby="review-queue-title">
        <div className="order-reviews__section-heading"><div>
          <p className="eyebrow">قائمة المراجعة</p><h2 id="review-queue-title">الطلبات المعلّمة</h2>
        </div><button type="button" disabled={busy} onClick={() => { void refresh(); }}>تحديث</button></div>
        <div className="order-reviews__filters" role="group" aria-label="حالة المراجعة">
          {filters.map((item) => <button key={item.value} type="button"
            disabled={busy} aria-pressed={filter === item.value} onClick={() => {
              setFilter(item.value); setPage(0); setSelectedId(null); setNotice(""); setError("");
            }}>{item.label}</button>)}
        </div>
        {reviews.isPending && <p role="status">جارٍ تحميل الطلبات…</p>}
        {reviews.isError && <div role="alert" className="order-reviews__message">
          <p>تعذر تحميل قائمة المراجعة.</p>
          <button type="button" onClick={() => { void reviews.refetch(); }}>إعادة المحاولة</button>
        </div>}
        {reviews.data && <>
          <p className="order-reviews__count">{reviews.data.totalElements} طلب في هذا العرض</p>
          {reviews.data.items.length === 0 ? <p className="order-reviews__empty">لا توجد طلبات مطابقة لهذه الحالة.</p>
            : <div className="order-reviews__items">{reviews.data.items.map((order) =>
              <button key={order.id} type="button"
                disabled={busy}
                className={`order-reviews__item${selectedId === order.id ? " order-reviews__item--selected" : ""}`}
                aria-pressed={selectedId === order.id} onClick={() => select(order.id)}>
                <span className="order-reviews__item-top"><strong><OrderNumber value={order.number} /></strong>
                  <span className={`order-reviews__state order-reviews__state--${order.reviewStatus.toLowerCase()}`}>
                    {statusLabel[order.reviewStatus]}</span></span>
                <span>{order.customerName || "عميل غير مذكور"}</span>
                <small>{order.manualLineCount} بند بسعر يدوي · أنشأه {order.creatorName}</small>
                <strong className="order-reviews__amount"><SarAmount value={order.grossTotal} /></strong>
              </button>)}</div>}
          <div className="order-reviews__pager">
            <button type="button" disabled={busy || page === 0}
              onClick={() => { setPage((current) => current - 1); setSelectedId(null); }}>السابق</button>
            <span>الصفحة {page + 1} من {Math.max(1, Math.ceil(reviews.data.totalElements / 20))}</span>
            <button type="button" disabled={busy || (page + 1) * 20 >= reviews.data.totalElements}
              onClick={() => { setPage((current) => current + 1); setSelectedId(null); }}>التالي</button>
          </div>
        </>}
      </section>

      <section className="order-reviews__detail-card" aria-labelledby="review-detail-title">
        <div className="order-reviews__section-heading"><div>
          <p className="eyebrow">قرار المدير</p><h2 id="review-detail-title">تفاصيل المراجعة</h2>
        </div></div>
        {!selectedId && <p className="order-reviews__empty">اختر طلباً من القائمة لعرض الأسعار اليدوية وسجل قراراته.</p>}
        {selectedId && detail.isPending && <p role="status">جارٍ تحميل تفاصيل المراجعة…</p>}
        {selectedId && detail.isError && <div role="alert" className="order-reviews__message">
          <p>تعذر تحميل تفاصيل المراجعة. قد يكون الطلب تغير أو لم يعد معلّماً.</p>
          <button type="button" onClick={() => { void detail.refetch(); }}>إعادة المحاولة</button>
        </div>}
        {detail.data && selectedId && !detail.isError && <>
          <div className="order-reviews__detail-summary">
            <div><span>الطلب</span><strong><OrderNumber value={detail.data.order.number} /></strong></div>
            <div><span>الحالة</span><strong>{statusLabel[detail.data.order.reviewStatus]}</strong></div>
            <div><span>حالة السداد</span><strong>{detail.data.order.financialStatus === "PAID" ? "مدفوع"
              : detail.data.order.financialStatus === "REFUNDED" ? "مسترد"
                : detail.data.order.financialStatus === "PARTIALLY_PAID" ? "مدفوع جزئياً"
                  : "بانتظار السداد"}</strong></div>
            <div><span>الفاتورة</span><strong>{detail.data.order.invoiceIssued ? "صدرت" : "لم تصدر"}</strong></div>
          </div>
          <Link className="order-reviews__order-link" to={`/orders/${encodeURIComponent(selectedId)}`}>
            عرض تفاصيل الطلب الكاملة</Link>
          <h3>البنود المسعّرة يدوياً</h3>
          <div className="order-reviews__lines">{detail.data.manualLines.map((line) =>
            <article key={line.position} className="order-reviews__line">
              <h4>{line.position}. {line.nameAr}</h4>
              <dl><div><dt>سعر الكتالوج المرجعي</dt><dd><SarAmount value={line.catalogUnitGross} /></dd></div>
                <div><dt>السعر اليدوي للوحدة</dt><dd><SarAmount value={line.appliedUnitGross} /></dd></div>
                <div><dt>الكمية</dt><dd><bdi dir="ltr">{line.quantity}</bdi> {line.unit}</dd></div></dl>
              {line.selectedOptionLabels && <p>المواصفات: {line.selectedOptionLabels}</p>}
              {line.note && <p>ملاحظة البند: {line.note}</p>}
            </article>)}</div>
          {detail.data.order.reviewNote && <p className="order-reviews__current-note">
            <strong>آخر سبب مسجل:</strong> {detail.data.order.reviewNote}</p>}
          <div className="order-reviews__decision">
            <label htmlFor="review-note">ملاحظة القرار <small>مطلوبة عند طلب مزيد من التحقيق</small></label>
            <textarea id="review-note" value={note} maxLength={2000} rows={3}
              disabled={busy || uncertain || stale || connection !== "online"}
              onChange={(event) => setNote(event.target.value)} />
            <div className="order-reviews__decision-actions">
              {detail.data.order.reviewStatus !== "ACCEPTED" &&
                <button type="button" className="order-reviews__accept"
                  disabled={busy || uncertain || stale || connection !== "online"}
                  onClick={() => { void decide("ACCEPT"); }}>قبول السعر اليدوي</button>}
              <button type="button" className="order-reviews__investigate"
                disabled={busy || uncertain || stale || connection !== "online"}
                onClick={() => { void decide("INVESTIGATE"); }}>إحالة لمزيد من التحقيق</button>
            </div>
            {error && <div className="order-reviews__message" role="alert"><p>{error}</p>
              {(uncertain || stale || error.includes("تغير")) && <button type="button"
                onClick={() => { void refresh(); }}>تحديث التفاصيل</button>}</div>}
            {notice && <p className="order-reviews__success" role="status">{notice}</p>}
          </div>
          <section className="order-reviews__history" aria-labelledby="review-history-title">
            <h3 id="review-history-title">سجل القرارات</h3>
            {detail.data.history.length === 0 ? <p>لم يُسجل قرار بعد.</p>
              : <ol>{detail.data.history.map((entry, index) => <li key={`${entry.orderVersion}-${index}`}>
                <strong>{historyLabel[entry.action]}</strong>
                <span>{entry.actorName} · {formatRiyadhDateTime(entry.createdAt)}</span>
                {entry.note && <p>{entry.note}</p>}
              </li>)}</ol>}
          </section>
        </>}
      </section>
    </div>
  </section>;
}
