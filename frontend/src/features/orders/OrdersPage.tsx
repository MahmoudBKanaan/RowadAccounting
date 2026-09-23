import { useEffect, useState, type FormEvent } from "react";
import { Link } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { hasGrant } from "../../app/session";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { normalizeDigits } from "../../shared/format/digits";
import { OrderNumber, PhoneNumber, SarAmount } from "../../shared/format/identifiers";
import { parseOptionalMobile } from "../../shared/format/phone";
import { FilterSelect, SearchFilter } from "../../shared/filters/SearchFilter";
import { useListUrlFilters } from "../../shared/filters/useListUrlFilters";
import { PaginatedTable, type TableColumn } from "../../shared/tables/PaginatedTable";
import { pageCount } from "../../shared/tables/page";
import { listOrders, type OrderListFilters, type OrderSummary } from "./ordersApi";
import "./orders.css";

const FILTER_KEYS = ["status", "issueState", "customerPhone", "from", "to", "sort"] as const;
const statuses = ["PENDING_PAYMENT", "PAID", "REFUNDED"] as const;
const issueStates = ["ISSUED", "UNISSUED"] as const;
const sorts = ["createdAt:desc", "createdAt:asc", "number:desc", "number:asc",
  "status:desc", "status:asc"] as const;
const statusKey = { PENDING_PAYMENT: "pending_payment", PAID: "paid",
  REFUNDED: "refunded" } as const;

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
  const filters = useListUrlFilters(FILTER_KEYS);
  const [phoneInput, setPhoneInput] = useState(filters.extra.customerPhone);
  const [phoneError, setPhoneError] = useState("");
  useEffect(() => { setPhoneInput(filters.extra.customerPhone); }, [filters.extra.customerPhone]);
  const status = statuses.find((value) => value === filters.extra.status);
  const issueState = issueStates.find((value) => value === filters.extra.issueState);
  const sort = sorts.find((value) => value === filters.extra.sort) ?? "createdAt:desc";
  const from = validDate(filters.extra.from);
  const to = validDate(filters.extra.to);
  const rangeError = (filters.extra.from && !from) || (filters.extra.to && !to)
    ? "أدخل تاريخاً صحيحاً بصيغة سنة-شهر-يوم، مثل 2026-09-23."
    : from && to && from > to ? "نهاية الفترة تسبق بدايتها." : "";
  const request: OrderListFilters = { page: filters.page, size: filters.size,
    search: filters.search, status, issueState, sort,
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

  const columns: TableColumn<OrderSummary>[] = [
    { key: "number", heading: "رقم الطلب", render: (item) =>
      <Link to={`/orders/${encodeURIComponent(item.id)}`}><OrderNumber value={item.number} /></Link> },
    { key: "customer", heading: "العميل", render: (item) => <>
      <strong>{item.customerName || "غير مذكور"}</strong>
      {item.customerPhone && <small><PhoneNumber value={item.customerPhone} /></small>}</> },
    { key: "status", heading: "الحالة المالية", render: (item) =>
      <StatusBadge status={statusKey[item.status]} /> },
    { key: "invoice", heading: "الفاتورة", render: (item) =>
      item.invoiceIssued ? "صدرت الفاتورة" : "لم تصدر الفاتورة" },
    { key: "creator", heading: "المنشئ", render: (item) => item.creatorName },
    { key: "created", heading: "تاريخ الإنشاء", render: (item) =>
      formatRiyadhDateTime(item.createdAt) },
    { key: "gross", heading: "الإجمالي الشامل", render: (item) =>
      <SarAmount value={item.grossTotal} /> },
    { key: "open", heading: "التفاصيل", render: (item) =>
      <Link to={`/orders/${encodeURIComponent(item.id)}`}>عرض الطلب</Link> },
  ];

  return <section className="orders-page" aria-labelledby="orders-title">
    <div className="orders-page__heading"><div><p className="eyebrow">سجل الطلبات</p>
      <h1 id="orders-title">الطلبات</h1>
      <p>تُعرض الطلبات التي تسمح بها صلاحيتك فقط. افتح الطلب لرؤية بنوده المحفوظة وإجراءاته المتاحة.</p>
    </div>{hasGrant(me, "orders.create") && <Link to="/orders/new">إنشاء طلب</Link>}</div>
    <div className="orders-page__filters">
      <SearchFilter label="ابحث برقم الطلب أو اسم العميل أو الجوال"
        value={filters.searchInput} onChange={filters.setSearchInput}
        onSubmit={filters.submitSearch} onClear={filters.clearSearch} />
      <FilterSelect label="الحالة المالية" value={status ?? ""}
        options={[{ value: "PENDING_PAYMENT", label: "بانتظار السداد" },
          { value: "PAID", label: "مدفوع" }, { value: "REFUNDED", label: "مسترد" }]}
        onChange={(value) => filters.setFilter("status", value)} />
      <FilterSelect label="حالة الفاتورة" value={issueState ?? ""}
        options={[{ value: "ISSUED", label: "صدرت الفاتورة" },
          { value: "UNISSUED", label: "لم تصدر الفاتورة" }]}
        onChange={(value) => filters.setFilter("issueState", value)} />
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
      <label>من تاريخ <input type="text" inputMode="numeric" dir="ltr"
        placeholder="2026-09-23" value={filters.extra.from} onChange={(event) =>
        filters.setFilter("from", normalizeDigits(event.target.value))} /></label>
      <label>إلى تاريخ <input type="text" inputMode="numeric" dir="ltr"
        placeholder="2026-09-23" value={filters.extra.to} onChange={(event) =>
        filters.setFilter("to", normalizeDigits(event.target.value))} /></label>
    </div>
    {rangeError && <p role="alert">{rangeError}</p>}
    {!rangeError && <PaginatedTable caption="قائمة الطلبات المسموح بها" columns={columns}
      pageData={orders.data} page={filters.page} size={filters.size}
      pending={orders.isPending} error={orders.error}
      onRetry={() => { void orders.refetch(); }} onPageChange={filters.setPage}
      onSizeChange={filters.setSize} rowKey={(item) => item.id}
      emptyMessage="لا توجد طلبات مطابقة لهذه الفلاتر." className="orders-table" />}
  </section>;
}
