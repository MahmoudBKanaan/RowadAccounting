import { useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type CurrentPositionRow } from "./reportsApi";

const fields = ["from", "to", "creatorId", "itemId"] as const;
type Field = typeof fields[number];
const labels: Record<Field, string> = {
  from: "من تاريخ إنشاء الطلب", to: "إلى تاريخ إنشاء الطلب",
  creatorId: "معرّف المنشئ", itemId: "معرّف الصنف",
};

export function CurrentFinancialPositionPage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const [draft, setDraft] = useState<Record<Field, string>>(() => Object.fromEntries(
    fields.map((field) => [field, params.get(field) ?? ""])) as Record<Field, string>);
  const request = new URLSearchParams(params);
  request.set("dateBasis", "creation");
  const result = useQuery({ queryKey: ["reports", me?.id, "current-financial-position", request.toString()],
    queryFn: ({ signal }) => getReport<CurrentPositionRow>("current-financial-position", request, signal),
    enabled: Boolean(me), retry: false });

  function submit(event: FormEvent) {
    event.preventDefault();
    const next = new URLSearchParams();
    for (const field of fields) {
      const value = draft[field].trim();
      if (value) next.set(field, value);
    }
    setParams(next);
  }

  const data = result.data;
  return <section aria-labelledby="position-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="position-title">المركز المالي الحالي</h1>
    <p>هذه قيم حالات الطلبات الحالية ضمن نطاق الإنشاء المحدد. المعلق مع المدفوع حالياً ليس مقبوضات نقدية ولا أرباحاً. الطلبات المستردة لا تدخل في المدفوع حالياً.</p>
    <form onSubmit={submit} className="form-grid">
      {fields.map((field) => <label key={field}>{labels[field]}
        <input type={field === "from" || field === "to" ? "date" : "text"}
          value={draft[field]} onChange={(event) => setDraft({ ...draft, [field]: event.target.value })} />
      </label>)}
      <button type="submit">تطبيق عوامل التصفية</button>
    </form>
    {result.isPending && <p>جارٍ تحميل التقرير…</p>}
    {result.isError && <p role="alert">{result.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}. عند اختيار صنف، تُحتسب قيمة الطلب المطابق بالكامل.</p>
      <dl>{Object.entries(data.filterDescription).map(([label, value]) =>
        <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
      <dl><dt>الرصيد المعلق</dt><dd><SarAmount value={String(data.totals.pendingBalance)} /></dd>
        <dt>المدفوع حالياً</dt><dd><SarAmount value={String(data.totals.currentlyPaid)} /></dd>
        <dt>الاستردادات المسجلة</dt><dd><SarAmount value={String(data.totals.recordedRefunds)} /></dd>
        <dt>قيمة الطلبات غير المستردة</dt><dd><SarAmount value={String(data.totals.nonRefundedOrderValue)} /></dd></dl>
      <div className="table-wrap"><table><thead><tr><th>الحالة الحالية</th>
        <th>عدد الطلبات</th><th>قيمة الطلبات</th></tr></thead><tbody>
        {data.rows.map((row) => <tr key={row.status}><td>{row.label}</td>
          <td>{row.orderCount}</td><td><SarAmount value={row.gross} /></td></tr>)}
      </tbody></table></div>
    </>}
  </section>;
}
