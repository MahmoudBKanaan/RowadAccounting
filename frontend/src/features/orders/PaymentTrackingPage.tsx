import { useEffect } from "react";
import { Link } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { hasGrant } from "../../app/session";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { OrderNumber, PhoneNumber, SarAmount } from "../../shared/format/identifiers";
import { useListUrlFilters } from "../../shared/filters/useListUrlFilters";
import { ListFeedback, Pagination } from "../../shared/tables/PaginatedTable";
import { pageCount } from "../../shared/tables/page";
import { listOrders, type OrderSummary } from "./ordersApi";
import "./payment-tracking.css";

const FILTER_KEYS = ["sort"] as const;
const sorts = ["createdAt:asc", "createdAt:desc", "number:asc", "number:desc"] as const;

function paidPercent(order: OrderSummary): number {
  const total = Number(order.grossTotal);
  if (!Number.isFinite(total) || total <= 0) return 0;
  return Math.min(100, Math.max(0, Number(order.paidTotal) / total * 100));
}

/** Follow-up list. The existing order-read API supplies every value and enforces scope. */
export function PaymentTrackingPage() {
  const { me } = useSession();
  const filters = useListUrlFilters(FILTER_KEYS);
  const sort = sorts.find((value) => value === filters.extra.sort) ?? "createdAt:asc";
  const request = { page: filters.page, size: filters.size, search: filters.search,
    status: "PARTIALLY_PAID" as const, sort };
  const orders = useQuery({ queryKey: ["payment-tracking", me?.id, request],
    queryFn: ({ signal }) => listOrders(request, signal), enabled: Boolean(me),
    retry: false, refetchInterval: 15_000 });

  useEffect(() => {
    if (orders.data && filters.page >= pageCount(orders.data.totalElements, filters.size)) {
      filters.setPage(pageCount(orders.data.totalElements, filters.size) - 1);
    }
  }, [orders.data, filters.page, filters.size, filters.setPage]);

  return <section className="payment-tracking" aria-labelledby="payment-tracking-title">
    <header className="payment-tracking__hero">
      <div><p className="eyebrow">متابعة التحصيل</p>
        <h1 id="payment-tracking-title">متابعة المدفوعات الجزئية</h1>
        <p>الطلبات التي بقي عليها مبلغ للسداد، مع بيانات العميل والمبلغ المستلم والمتبقي.
          افتح الطلب لمراجعة الدفعات السابقة وتنسيق استكمال السداد.</p></div>
      <div className="payment-tracking__count" aria-live="polite">
        <span>طلبات مدفوعة جزئياً</span>
        <strong>{orders.data?.totalElements ?? "—"}</strong>
      </div>
    </header>

    <div className="payment-tracking__toolbar">
      <form role="search" onSubmit={(event) => { event.preventDefault(); filters.submitSearch(); }}>
        <label htmlFor="payment-tracking-search">البحث عن عميل أو رقم طلب</label>
        <div className="payment-tracking__search-row">
          <input id="payment-tracking-search" type="search" maxLength={200}
            placeholder="اسم العميل، رقم الطلب أو الجوال"
            value={filters.searchInput}
            onChange={(event) => filters.setSearchInput(event.target.value)} />
          <button type="submit">بحث</button>
        </div>
      </form>
      <label>ترتيب المتابعة
        <select value={sort} onChange={(event) => filters.setFilter("sort", event.target.value)}>
          <option value="createdAt:asc">الأقدم أولاً</option>
          <option value="createdAt:desc">الأحدث أولاً</option>
          <option value="number:asc">رقم الطلب تصاعدياً</option>
          <option value="number:desc">رقم الطلب تنازلياً</option>
        </select>
      </label>
      <button type="button" className="payment-tracking__refresh"
        onClick={() => { void orders.refetch(); }}>تحديث القائمة</button>
    </div>

    <ListFeedback pending={orders.isPending} error={orders.error}
      empty={!orders.data?.items.length} onRetry={() => { void orders.refetch(); }}
      emptyMessage="لا توجد طلبات مدفوعة جزئياً مطابقة للبحث." />
    {!orders.isPending && !orders.error && orders.data && orders.data.items.length > 0 &&
      <ul className="payment-tracking__list" aria-label="الطلبات المدفوعة جزئياً">
        {orders.data.items.map((order) => <li key={order.id} className="payment-tracking__card">
          <div className="payment-tracking__card-head">
            <div><span className="payment-tracking__overline">طلب رقم <OrderNumber value={order.number} /></span>
              <h2>{order.customerName || "عميل غير مذكور"}</h2></div>
            <span className="payment-tracking__state">مدفوع جزئياً</span>
          </div>
          <div className="payment-tracking__contact">
            <span>جوال العميل</span>
            {order.customerPhone ? <a href={`tel:${order.customerPhone}`}>
              <PhoneNumber value={order.customerPhone} /></a>
              : <strong>لا يوجد رقم محفوظ</strong>}
          </div>
          <dl className="payment-tracking__amounts">
            <div><dt>إجمالي الطلب</dt><dd><SarAmount value={order.grossTotal} /></dd></div>
            <div><dt>المبلغ المدفوع</dt><dd><SarAmount value={order.paidTotal} /></dd></div>
            <div className="payment-tracking__remaining"><dt>المبلغ المتبقي</dt>
              <dd><SarAmount value={order.remainingBalance} /></dd></div>
          </dl>
          <div className="payment-tracking__progress" role="progressbar"
            aria-label={`نسبة سداد الطلب ${order.number}`}
            aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(paidPercent(order))}>
            <span style={{ width: `${paidPercent(order)}%` }} /></div>
          <div className="payment-tracking__card-foot">
            <span>أُنشئ {formatRiyadhDateTime(order.createdAt)}</span>
            <div><Link to={`/orders/${encodeURIComponent(order.id)}`}>عرض الطلب والدفعات</Link>
              {hasGrant(me, "payments.confirm") && <Link className="payment-tracking__pay"
                to={`/orders/${encodeURIComponent(order.id)}#order-payment-action`}>
                تسجيل دفعة جديدة</Link>}</div>
          </div>
        </li>)}
      </ul>}
    <Pagination page={filters.page} size={filters.size}
      totalElements={orders.data?.totalElements ?? 0}
      pending={orders.isPending || Boolean(orders.error)}
      onPageChange={filters.setPage} onSizeChange={filters.setSize} />
  </section>;
}
