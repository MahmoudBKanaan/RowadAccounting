import { useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type OrderRegisterRow } from "./reportsApi";

const fields = ["from", "to", "status", "creatorId", "customer", "customerPhone",
  "number", "itemId", "issueState"] as const;
type Field = typeof fields[number];
const labels: Record<Field, string> = {
  from: "من تاريخ الإنشاء", to: "إلى تاريخ الإنشاء", status: "حالة الطلب",
  creatorId: "معرّف المنشئ", customer: "اسم العميل", customerPhone: "رقم الجوال",
  number: "رقم الطلب", itemId: "معرّف الصنف", issueState: "حالة إصدار الفاتورة",
};
const statusLabels: Record<OrderRegisterRow["status"], string> = {
  PENDING_PAYMENT: "بانتظار السداد", PARTIALLY_PAID: "مدفوع جزئياً", PAID: "مدفوع", REFUNDED: "مسترد",
};

export function OrderRegisterPage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const [draft, setDraft] = useState<Record<Field, string>>(() => Object.fromEntries(
    fields.map((field) => [field, params.get(field) ?? ""])) as Record<Field, string>);
  const request = new URLSearchParams(params);
  request.set("dateBasis", "creation");
  const result = useQuery({ queryKey: ["reports", me?.id, "order-register", request.toString()],
    queryFn: ({ signal }) => getReport<OrderRegisterRow>("order-register", request, signal),
    enabled: Boolean(me), retry: false });

  function submit(event: FormEvent) {
    event.preventDefault();
    const next = new URLSearchParams();
    for (const field of fields) {
      const value = draft[field].trim();
      if (value) next.set(field, value);
    }
    next.set("page", "0");
    setParams(next);
  }

  function page(nextPage: number) {
    const next = new URLSearchParams(params);
    next.set("page", String(nextPage));
    setParams(next);
  }

  const data = result.data;
  return <section aria-labelledby="register-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="register-title">سجل الطلبات</h1>
    <p>تاريخ التقرير هو تاريخ إنشاء الطلب. عند اختيار صنف، تظهر الطلبات المطابقة وتُحتسب قيمة كل طلب بالكامل.</p>
    <form onSubmit={submit} className="form-grid">
      {fields.map((field) => <label key={field}>{labels[field]}
        {field === "status" ? <select value={draft.status} onChange={(event) =>
          setDraft({ ...draft, status: event.target.value })}>
          <option value="">الكل</option><option value="PENDING_PAYMENT">بانتظار السداد</option>
          <option value="PARTIALLY_PAID">مدفوع جزئياً</option>
          <option value="PAID">مدفوع</option><option value="REFUNDED">مسترد</option>
        </select> : field === "issueState" ? <select value={draft.issueState} onChange={(event) =>
          setDraft({ ...draft, issueState: event.target.value })}>
          <option value="">الكل</option><option value="ISSUED">صدرت</option>
          <option value="UNISSUED">لم تصدر</option>
        </select> : <input type={field === "from" || field === "to" ? "date" : "text"}
          inputMode={field === "number" || field === "customerPhone" ? "numeric" : undefined}
          value={draft[field]} onChange={(event) => setDraft({ ...draft, [field]: event.target.value })} />}
      </label>)}
      <button type="submit">تطبيق عوامل التصفية</button>
    </form>
    {result.isPending && <p>جارٍ تحميل التقرير…</p>}
    {result.isError && <p role="alert">{result.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}. عدد الطلبات المطابقة: {data.totalElements}.</p>
      <dl>{Object.entries(data.filterDescription).map(([label, value]) =>
        <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
      <dl><dt>إجمالي الخصم</dt><dd><SarAmount value={String(data.totals.discount)} /></dd>
        <dt>الصافي</dt><dd><SarAmount value={String(data.totals.net)} /></dd>
        <dt>ضريبة القيمة المضافة</dt><dd><SarAmount value={String(data.totals.vat)} /></dd>
        <dt>الإجمالي الشامل</dt><dd><SarAmount value={String(data.totals.gross)} /></dd></dl>
      <div className="table-wrap"><table><thead><tr><th>رقم الطلب</th><th>المنشئ</th>
        <th>العميل</th><th>الحالة</th><th>الفاتورة</th><th>الخصم</th>
        <th>الصافي</th><th>الضريبة</th><th>الإجمالي</th><th>الإنشاء</th><th>الإصدار</th>
      </tr></thead><tbody>{data.rows.map((row) => <tr key={row.id}>
        <td><Link to={`/orders/${row.id}`}>{row.number}</Link></td><td>{row.creator}</td>
        <td>{row.customer || "غير مذكور"}</td><td>{statusLabels[row.status]}</td>
        <td>{row.issued ? "صدرت" : "لم تصدر"}</td>
        <td><SarAmount value={row.discount} /></td><td><SarAmount value={row.net} /></td>
        <td><SarAmount value={row.vat} /></td><td><SarAmount value={row.gross} /></td>
        <td>{formatRiyadhDateTime(row.createdAt)}</td>
        <td>{row.issuedAt ? formatRiyadhDateTime(row.issuedAt) : "—"}</td>
      </tr>)}</tbody></table></div>
      {data.totalElements === 0 && <p>لا توجد نتائج مطابقة.</p>}
      <nav aria-label="صفحات التقرير"><button type="button" disabled={data.page === 0}
        onClick={() => page(data.page - 1)}>السابق</button>
        <span>الصفحة {data.page + 1}</span>
        <button type="button" disabled={(data.page + 1) * data.size >= data.totalElements}
          onClick={() => page(data.page + 1)}>التالي</button></nav>
    </>}
  </section>;
}
