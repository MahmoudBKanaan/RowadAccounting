import { useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type InternalVatRow } from "./reportsApi";

export function InternalVatPage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const [basis, setBasis] = useState(params.get("dateBasis") ?? "");
  const [from, setFrom] = useState(params.get("from") ?? "");
  const [to, setTo] = useState(params.get("to") ?? "");
  const request = new URLSearchParams(params);
  const result = useQuery({ queryKey: ["reports", me?.id, "internal-vat", request.toString()],
    queryFn: ({ signal }) => getReport<InternalVatRow>("internal-vat", request, signal),
    enabled: Boolean(me && request.has("dateBasis")), retry: false });

  function submit(event: FormEvent) {
    event.preventDefault();
    if (!basis) return;
    const next = new URLSearchParams({ dateBasis: basis, page: "0" });
    if (from) next.set("from", from);
    if (to) next.set("to", to);
    setParams(next);
  }
  const data = result.data;
  return <section aria-labelledby="vat-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="vat-title">ملخص ضريبة القيمة المضافة الداخلي</h1>
    <p>بيانات تشغيلية داخلية، وليست إقراراً ضريبياً نظامياً. اختر أساس التاريخ صراحةً.
      تبقى القيمة الأصلية للفاتورة بعد الاسترداد؛ السداد والاسترداد تخصيصات منفصلة.
      القيمة الحالية غير المستردة تستبعد الفواتير المستردة بالفعل.</p>
    <form onSubmit={submit} className="form-grid">
      <label>أساس التاريخ<select required value={basis} onChange={(event) => setBasis(event.target.value)}>
        <option value="">اختر أساس التاريخ</option><option value="issue">تاريخ إصدار الفاتورة</option>
        <option value="event">تاريخ السداد أو الاسترداد الفعلي</option>
      </select></label>
      <label>من تاريخ<input type="date" value={from} onChange={(event) => setFrom(event.target.value)} /></label>
      <label>إلى تاريخ<input type="date" value={to} onChange={(event) => setTo(event.target.value)} /></label>
      <button type="submit">عرض الملخص</button>
    </form>
    {!request.has("dateBasis") && <p>اختر أساس التاريخ لعرض البيانات.</p>}
    {result.isPending && request.has("dateBasis") && <p>جارٍ تحميل التقرير…</p>}
    {result.isError && <p role="alert">{result.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}.</p>
      <dl>{Object.entries(data.filterDescription).map(([label, value]) =>
        <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
      <div className="table-wrap"><table><thead><tr><th>مصدر القيمة</th>
        <th>عدد السجلات</th><th>الصافي</th><th>الضريبة</th><th>الإجمالي</th>
      </tr></thead><tbody>{data.rows.map((row) => <tr key={row.source}>
        <td>{row.label}</td><td>{row.count}</td><td><SarAmount value={row.net} /></td>
        <td><SarAmount value={row.vat} /></td><td><SarAmount value={row.gross} /></td>
      </tr>)}</tbody></table></div>
      <p>المبالغ في الصفوف مستقلة؛ لا تجمع القيمة الأصلية مع السداد أو تطرح الاسترداد من القيمة الحالية مرة ثانية.</p>
    </>}
  </section>;
}
