import { useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type ProductServiceRow } from "./reportsApi";

const fields = ["dateBasis", "from", "to", "itemId", "categoryId", "status", "creatorId"] as const;
type Field = typeof fields[number];
const labels: Record<Field, string> = {
  dateBasis: "أساس التاريخ", from: "من تاريخ", to: "إلى تاريخ",
  itemId: "معرّف الصنف", categoryId: "معرّف التصنيف",
  status: "حالة الطلب الحالية", creatorId: "معرّف منشئ الطلب",
};

export function ProductServicePage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const [draft, setDraft] = useState<Record<Field, string>>(() => {
    const initial = {} as Record<Field, string>;
    for (const field of fields) {
      initial[field] = params.get(field) ?? (field === "dateBasis" ? "creation" : "");
    }
    return initial;
  });
  const request = new URLSearchParams(params);
  if (!request.has("dateBasis")) request.set("dateBasis", "creation");
  const result = useQuery({ queryKey: ["reports", me?.id, "products-services", request.toString()],
    queryFn: ({ signal }) => getReport<ProductServiceRow>("products-services", request, signal),
    enabled: Boolean(me), retry: false });

  function submit(event: FormEvent) {
    event.preventDefault();
    const next = new URLSearchParams();
    for (const field of fields) if (draft[field].trim()) next.set(field, draft[field].trim());
    next.set("page", "0");
    setParams(next);
  }
  function page(nextPage: number) {
    const next = new URLSearchParams(params);
    next.set("page", String(nextPage));
    setParams(next);
  }
  const data = result.data;
  const quantities = data?.totals.quantityByUnit;
  return <section aria-labelledby="products-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="products-title">المنتجات والخدمات</h1>
    <p>القيم من بنود الطلبات المحفوظة بعد توزيع الخصم. تصفية الصنف أو التصنيف تجمع البنود المطابقة فقط. تظهر الكميات لكل وحدة على حدة.</p>
    <form onSubmit={submit} className="form-grid">
      {fields.map((field) => <label key={field}>{labels[field]}
        {field === "dateBasis" ? <select value={draft.dateBasis} onChange={(event) =>
          setDraft({ ...draft, dateBasis: event.target.value })}>
          <option value="creation">تاريخ إنشاء الطلب</option>
          <option value="issue">تاريخ إصدار الفاتورة</option>
        </select> : field === "status" ? <select value={draft.status} onChange={(event) =>
          setDraft({ ...draft, status: event.target.value })}>
          <option value="">الكل</option><option value="PENDING_PAYMENT">بانتظار السداد</option>
          <option value="PARTIALLY_PAID">مدفوع جزئياً</option>
          <option value="PAID">مدفوع</option><option value="REFUNDED">مسترد</option>
        </select> : <input type={field === "from" || field === "to" ? "date" : "text"}
          value={draft[field]} onChange={(event) => setDraft({ ...draft, [field]: event.target.value })} />}
      </label>)}
      <button type="submit">تطبيق عوامل التصفية</button>
    </form>
    {result.isPending && <p>جارٍ تحميل التقرير…</p>}
    {result.isError && <p role="alert">{result.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}. عدد مجموعات البنود المطابقة: {data.totalElements}.</p>
      <dl>{Object.entries(data.filterDescription).map(([label, value]) =>
        <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
      <dl><div><dt>الكميات حسب الوحدة</dt><dd>{quantities && typeof quantities === "object"
        && Object.entries(quantities).length ? Object.entries(quantities).map(([unit, count]) =>
          <span key={unit}>{count} {unit}؛ </span>) : "لا توجد كميات"}</dd></div>
        {(["discount", "net", "vat", "gross"] as const).map((key) =>
          <div key={key}><dt>{{ discount: "الخصم", net: "الصافي", vat: "الضريبة", gross: "الإجمالي" }[key]}</dt>
            <dd><SarAmount value={String(data.totals[key])} /></dd></div>)}</dl>
      <div className="table-wrap"><table><thead><tr><th>الصنف</th><th>التصنيف</th>
        <th>النوع</th><th>الوحدة</th><th>الكمية</th><th>الخصم</th>
        <th>الصافي</th><th>الضريبة</th><th>الإجمالي</th>
      </tr></thead><tbody>{data.rows.map((row) => <tr key={`${row.itemId}:${row.categoryId}:${row.item}:${row.unit}`}>
        <td>{row.item}</td><td>{row.category}</td><td>{row.kind === "PRODUCT" ? "منتج" : "خدمة"}</td>
        <td>{row.unit}</td><td>{row.quantity} {row.unit}</td>
        <td><SarAmount value={row.discount} /></td><td><SarAmount value={row.net} /></td>
        <td><SarAmount value={row.vat} /></td><td><SarAmount value={row.gross} /></td>
      </tr>)}</tbody></table></div>
      {data.totalElements === 0 && <p>لا توجد بنود مطابقة.</p>}
      <nav aria-label="صفحات التقرير"><button type="button" disabled={data.page === 0}
        onClick={() => page(data.page - 1)}>السابق</button>
        <span>الصفحة {data.page + 1}</span>
        <button type="button" disabled={(data.page + 1) * data.size >= data.totalElements}
          onClick={() => page(data.page + 1)}>التالي</button></nav>
    </>}
  </section>;
}
