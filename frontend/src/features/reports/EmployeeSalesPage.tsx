import { useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type EmployeeSalesRow } from "./reportsApi";

const fields = ["dateBasis", "from", "to", "creatorId", "status", "itemId"] as const;
type Field = typeof fields[number];
const labels: Record<Field, string> = {
  dateBasis: "أساس التاريخ", from: "من تاريخ", to: "إلى تاريخ",
  creatorId: "معرّف منشئ الطلب", status: "حالة الطلب الحالية", itemId: "معرّف الصنف",
};
const moneyFields = ["createdValue", "issuedValue", "paidValue", "pendingValue",
  "refundedValue", "discount"] as const;
const moneyLabels: Record<typeof moneyFields[number], string> = {
  createdValue: "قيمة الطلبات المختارة", issuedValue: "القيمة المصدرة",
  paidValue: "المدفوع حالياً", pendingValue: "المعلق حالياً",
  refundedValue: "قيمة الطلبات المستردة", discount: "الخصومات",
};

export function EmployeeSalesPage() {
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
  const result = useQuery({ queryKey: ["reports", me?.id, "sales-by-employee", request.toString()],
    queryFn: ({ signal }) => getReport<EmployeeSalesRow>(
      "sales-by-employee", request, signal), enabled: Boolean(me), retry: false });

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
  return <section aria-labelledby="employee-sales-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="employee-sales-title">المبيعات حسب الموظف</h1>
    <p>تُنسب الطلبات إلى منشئها، لا إلى أمين الصندوق الذي أكد السداد. اختر تاريخ الإنشاء أو الإصدار صراحةً؛ قيم السداد والمعلق والاسترداد هي الحالة الحالية للطلبات المختارة.</p>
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
      <p>أساس التاريخ: {data.dateBasisLabel}. عدد الموظفين المطابقين: {data.totalElements}.</p>
      <dl><dt>عدد الطلبات</dt><dd>{String(data.totals.orderCount)}</dd>
        {moneyFields.map((field) => <div key={field}><dt>{moneyLabels[field]}</dt>
          <dd><SarAmount value={String(data.totals[field])} /></dd></div>)}</dl>
      <div className="table-wrap"><table><thead><tr><th>منشئ الطلب</th><th>عدد الطلبات</th>
        {moneyFields.map((field) => <th key={field}>{moneyLabels[field]}</th>)}
      </tr></thead><tbody>{data.rows.map((row) => <tr key={row.creatorId}>
        <td>{row.creator}</td><td>{row.orderCount}</td>
        {moneyFields.map((field) => <td key={field}><SarAmount value={row[field]} /></td>)}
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
