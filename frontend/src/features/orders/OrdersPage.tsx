import { useEffect, useMemo, useState, type FormEvent } from "react";
import { Link } from "react-router";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { hasGrant } from "../../app/session";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { normalizeDigits } from "../../shared/format/digits";
import { OrderNumber, PhoneNumber, SarAmount } from "../../shared/format/identifiers";
import { parseOptionalMobile } from "../../shared/format/phone";
import { FilterSelect } from "../../shared/filters/SearchFilter";
import { useListUrlFilters } from "../../shared/filters/useListUrlFilters";
import { PaginatedTable, type TableColumn } from "../../shared/tables/PaginatedTable";
import { pageCount } from "../../shared/tables/page";
import { listOrders, type OrderListFilters, type OrderSummary } from "./ordersApi";
import { OrderListActionDialog } from "./OrderListActionDialog";
import { OrderListRefundDialog } from "./OrderListRefundDialog";
import "./orders.css";

const FILTER_KEYS = ["status", "customerPhone", "from", "to", "sort"] as const;
const statuses = ["PENDING_PAYMENT", "PARTIALLY_PAID", "PAID", "REFUNDED"] as const;
const sorts = ["createdAt:desc", "createdAt:asc", "number:desc", "number:asc",
  "status:desc", "status:asc"] as const;
const statusKey = { PENDING_PAYMENT: "pending_payment", PARTIALLY_PAID: "partially_paid", PAID: "paid",
  REFUNDED: "refunded" } as const;
const orderRowKey = (item: OrderSummary) => item.id;

function validDate(value: string): string {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return "";
  const date = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value ? value : "";
}

/** URL dates are Riyadh Gregorian days; the API receives inclusive start/exclusive end instants. */
function riyadhDayBound(value: string, nextDay: boolean): string | undefined {
  if (!value) return undefined;
  const [year, month, day] = value.split("-").map(Number);
  return new Date(Date.UTC(year, month - 1, day + (nextDay ? 1 : 0))
    - 3 * 60 * 60 * 1000).toISOString();
}

export function OrdersPage() {
  const { me } = useSession();
  const cache = useQueryClient();
  const filters = useListUrlFilters(FILTER_KEYS);
  const [activeAction, setActiveAction] = useState<{
    kind: "print" | "payment" | "refund"; orderId: string } | null>(null);
  const [filtersExpanded, setFiltersExpanded] = useState(false);
  const [phoneInput, setPhoneInput] = useState(filters.extra.customerPhone);
  const [phoneError, setPhoneError] = useState("");
  useEffect(() => { setPhoneInput(filters.extra.customerPhone); }, [filters.extra.customerPhone]);
  const status = statuses.find((value) => value === filters.extra.status);
  const sort = sorts.find((value) => value === filters.extra.sort) ?? "createdAt:desc";
  const activeFilterCount = [filters.search, status,
    filters.extra.customerPhone, filters.extra.from, filters.extra.to]
    .filter(Boolean).length + Number(sort !== "createdAt:desc");
  const from = validDate(filters.extra.from);
  const to = validDate(filters.extra.to);
  const rangeError = (filters.extra.from && !from) || (filters.extra.to && !to)
    ? "أدخل تاريخاً صحيحاً بصيغة سنة-شهر-يوم، مثل 2026-09-23."
    : from && to && from > to ? "نهاية الفترة تسبق بدايتها." : "";
  const request: OrderListFilters = { page: filters.page, size: filters.size,
    search: filters.search, status, sort,
    ...(filters.extra.customerPhone ? { customerPhone: filters.extra.customerPhone } : {}),
    ...(from ? { createdFrom: riyadhDayBound(from, false) } : {}),
    ...(to ? { createdTo: riyadhDayBound(to, true) } : {}) };
  const orders = useQuery({ queryKey: ["orders", me?.id, request],
    queryFn: ({ signal }) => listOrders(request, signal),
    enabled: Boolean(me) && !rangeError, retry: false });

  useEffect(() => {
    if (orders.data && filters.page >= pageCount(orders.data.totalElements, filters.size)) {
      filters.setPage(pageCount(orders.data.totalElements, filters.size) - 1);
    }
  }, [orders.data, filters.page, filters.size, filters.setPage]);

  function applyPhone(event: FormEvent) {
    event.preventDefault();
    try {
      const normalized = parseOptionalMobile(phoneInput);
      setPhoneError(""); filters.setFilter("customerPhone", normalized ?? "");
    } catch (failure) {
      setPhoneError(failure instanceof Error ? failure.message : "رقم الجوال غير صالح.");
    }
  }

  function resetFilters() {
    setPhoneInput("");
    setPhoneError("");
    filters.resetFilters();
  }

  const columns: TableColumn<OrderSummary>[] = useMemo(() => [
    { key: "number", heading: "رقم الطلب", render: (item) =>
      <Link className="orders-table__number-link"
        to={`/orders/${encodeURIComponent(item.id)}`}><OrderNumber value={item.number} /></Link> },
    { key: "customer", heading: "العميل", render: (item) => <>
      <strong>{item.customerName || "غير مذكور"}</strong>
      {item.customerPhone && <small><PhoneNumber value={item.customerPhone} /></small>}</> },
    { key: "status", heading: "الحالة المالية", render: (item) =>
      <StatusBadge status={statusKey[item.status]} /> },
    { key: "review", heading: "مراجعة المدير", render: (item) =>
      item.manualReviewRequired ? <strong className="order-review-flag">{
        item.reviewStatus === "ACCEPTED" ? "سعر يدوي مقبول"
          : item.reviewStatus === "INVESTIGATING" ? "قيد التحقيق" : "بانتظار المراجعة"
      }</strong> : "—" },
    { key: "invoice", heading: "مستند الطباعة", render: (item) =>
      item.status === "PENDING_PAYMENT" ? "عرض سعر"
        : item.status === "PARTIALLY_PAID" ? "إيصال دفعة جزئية" : "فاتورة ضريبية" },
    { key: "creator", heading: "المنشئ", render: (item) => item.creatorName },
    { key: "created", heading: "تاريخ الإنشاء", render: (item) =>
      formatRiyadhDateTime(item.createdAt) },
    { key: "gross", heading: "الإجمالي الشامل", render: (item) =>
      <SarAmount value={item.grossTotal} /> },
    { key: "actions", heading: "الإجراءات", className: "orders-table__actions-cell",
      render: (item) => {
        const path = `/orders/${encodeURIComponent(item.id)}`;
        const ownsOrder = me?.id === item.createdBy;
        const allowed = (name: string) => item.availableActions?.some((action) =>
          action.name === name && action.permitted) === true;
        const canPrint = hasGrant(me, "documents.print.all")
            || (ownsOrder && hasGrant(me, "documents.print.own"));
        return <div className="orders-table__actions" role="group"
          aria-label={`إجراءات الطلب ${item.number}`}>
          <Link className="orders-table__action orders-table__action--primary" to={path}>عرض الطلب</Link>
          {allowed("UPDATE") && <Link className="orders-table__action"
            to={`${path}/edit`}>تعديل</Link>}
          {allowed("DELETE") && <Link className="orders-table__action"
            to={`${path}#order-manage-action`}>حذف</Link>}
          {item.status === "PENDING_PAYMENT" && hasGrant(me, "payments.confirm") &&
            <button type="button" className="orders-table__action"
              onClick={() => setActiveAction({ kind: "payment", orderId: item.id })}>
              تأكيد السداد</button>}
          {item.status === "PARTIALLY_PAID" && hasGrant(me, "payments.confirm") &&
            <Link className="orders-table__action" to={`${path}#order-payment-action`}>
              استكمال السداد</Link>}
          {item.status === "PAID" && me?.protectedManager && hasGrant(me, "refunds.confirm") &&
            <button type="button" className="orders-table__action"
              onClick={() => setActiveAction({ kind: "refund", orderId: item.id })}>
              تأكيد الاسترداد</button>}
          {canPrint && <button type="button" className="orders-table__action"
            onClick={() => setActiveAction({ kind: "print", orderId: item.id })}>
            {item.status === "PENDING_PAYMENT" ? "طباعة عرض السعر"
              : item.status === "PARTIALLY_PAID" ? "طباعة إيصال الدفعة"
                : "طباعة الفاتورة الضريبية"}
          </button>}
          {ownsOrder && hasGrant(me, "tasks.create") && <Link className="orders-table__action"
            to={`/tasks/new?orderId=${encodeURIComponent(item.id)}`}>إنشاء مهمة</Link>}
        </div>;
      } },
  ], [me]);

  return <section className="orders-page" aria-labelledby="orders-title">
    <div className="orders-page__heading"><div><p className="eyebrow">سجل الطلبات</p>
      <h1 id="orders-title">الطلبات</h1>
      <p>تُعرض الطلبات التي تسمح بها صلاحيتك فقط. افتح الطلب لرؤية بنوده المحفوظة وإجراءاته المتاحة.</p>
    </div><div className="orders-page__actions">
      {(hasGrant(me, "orders.create") || hasGrant(me, "payments.confirm")) &&
        <Link className="orders-page__create" to="/orders/new">
          {hasGrant(me, "orders.create") ? "إنشاء طلب" : "استكمال سداد"}</Link>}
      <button type="button" className="orders-page__filters-toggle"
        aria-controls="orders-filters" aria-expanded={filtersExpanded}
        onClick={() => setFiltersExpanded((expanded) => !expanded)}>
        الفلاتر{activeFilterCount > 0 ? ` (${activeFilterCount})` : ""}
      </button>
    </div></div>
    <section id="orders-filters" className="orders-page__filters" role="region"
      aria-label="فلاتر الطلبات" hidden={!filtersExpanded}>
      <div className="orders-page__filters-heading">
        <div><h2>تصفية الطلبات</h2>
          <p>اختر معايير البحث لعرض الطلبات المطلوبة.</p></div>
        <button type="button" className="orders-page__filters-reset"
          onClick={resetFilters}>إعادة ضبط الفلاتر</button>
      </div>
      <div className="orders-page__filters-grid">
      <form className="orders-page__search" role="search" aria-label="البحث في الطلبات"
        onSubmit={(event) => { event.preventDefault(); filters.submitSearch(); }}>
        <div className="orders-page__search-field">
          <input type="search" role="searchbox" inputMode="search" maxLength={200}
            aria-label="ابحث برقم الطلب أو اسم العميل أو الجوال"
            placeholder="ابحث برقم الطلب أو اسم العميل أو الجوال"
            value={filters.searchInput}
            onChange={(event) => filters.setSearchInput(event.target.value)} />
          {filters.searchInput && <button type="button" className="orders-page__search-clear"
            onClick={filters.clearSearch}>مسح</button>}
          <button type="submit" className="orders-page__search-submit">بحث</button>
        </div>
      </form>
      <FilterSelect label="الحالة المالية" value={status ?? ""}
        options={[{ value: "PENDING_PAYMENT", label: "بانتظار السداد" },
          { value: "PARTIALLY_PAID", label: "مدفوع جزئياً" },
          { value: "PAID", label: "مدفوع" }, { value: "REFUNDED", label: "مسترد" }]}
        onChange={(value) => filters.setFilter("status", value)} />
      <FilterSelect label="الترتيب" value={sort}
        options={[{ value: "createdAt:desc", label: "الأحدث أولاً" },
          { value: "createdAt:asc", label: "الأقدم أولاً" },
          { value: "number:desc", label: "رقم الطلب تنازلياً" },
          { value: "number:asc", label: "رقم الطلب تصاعدياً" },
          { value: "status:desc", label: "الحالة تنازلياً" },
          { value: "status:asc", label: "الحالة تصاعدياً" }]}
        onChange={(value) => filters.setFilter("sort", value)} />
      <form className="orders-page__phone" onSubmit={applyPhone}>
        <label htmlFor="orders-phone">جوال العميل</label>
        <div><input id="orders-phone" type="tel" inputMode="tel" dir="ltr"
          maxLength={10} value={phoneInput} placeholder="05xxxxxxxx"
          onChange={(event) => { setPhoneInput(normalizeDigits(event.target.value)); setPhoneError(""); }} />
          <button type="submit">تطبيق</button>
          {filters.extra.customerPhone && <button type="button" onClick={() => {
            setPhoneInput(""); setPhoneError(""); filters.setFilter("customerPhone", "");
          }}>مسح</button>}</div>
        {phoneError && <span role="alert">{phoneError}</span>}
      </form>
      <label>من تاريخ <input type="date" value={from}
        onChange={(event) => filters.setFilter("from", event.target.value)} /></label>
      <label>إلى تاريخ <input type="date" value={to}
        onChange={(event) => filters.setFilter("to", event.target.value)} /></label>
      </div>
    </section>
    {rangeError && <p role="alert">{rangeError}</p>}
    {!rangeError && <PaginatedTable caption="قائمة الطلبات المسموح بها" columns={columns}
      pageData={orders.data} page={filters.page} size={filters.size}
      pending={orders.isPending} error={orders.error}
      onRetry={() => { void orders.refetch(); }} onPageChange={filters.setPage}
      onSizeChange={filters.setSize} rowKey={orderRowKey}
      emptyMessage="لا توجد طلبات مطابقة لهذه الفلاتر." className="orders-table"
      mobileCards />}
    {activeAction?.kind === "refund" && <OrderListRefundDialog
      key={`refund:${activeAction.orderId}`} orderId={activeAction.orderId}
      onClose={() => setActiveAction(null)} onRefunded={async () => {
        await cache.invalidateQueries({ queryKey: ["orders"] });
        await cache.invalidateQueries({ queryKey: ["order-detail", activeAction.orderId] });
        await cache.invalidateQueries({ queryKey: ["task-eligible-orders"] });
        await cache.invalidateQueries({ queryKey: ["task-order-items", activeAction.orderId] });
      }} />}
    {activeAction && activeAction.kind !== "refund" && <OrderListActionDialog
      key={`${activeAction.kind}:${activeAction.orderId}`}
      action={activeAction.kind} orderId={activeAction.orderId}
      onClose={() => setActiveAction(null)} onPaid={async () => {
        await cache.invalidateQueries({ queryKey: ["orders"] });
        await cache.invalidateQueries({ queryKey: ["payment-tracking"] });
        await cache.invalidateQueries({ queryKey: ["order-detail", activeAction.orderId] });
        await cache.invalidateQueries({ queryKey: ["task-eligible-orders"] });
        await cache.invalidateQueries({ queryKey: ["task-order-items", activeAction.orderId] });
      }} />}
  </section>;
}
