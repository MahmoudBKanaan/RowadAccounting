import { useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type PaymentRefundActivityRow } from "./reportsApi";

const fields = ["from", "to", "actorId", "eventType", "orderId"] as const;
type Field = typeof fields[number];
const labels: Record<Field, string> = {
  from: "من تاريخ الحركة", to: "إلى تاريخ الحركة",
  actorId: "معرّف منفذ الحركة", eventType: "نوع الحركة", orderId: "معرّف الطلب",
};

export function PaymentRefundActivityPage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const [draft, setDraft] = useState<Record<Field, string>>(() => Object.fromEntries(
    fields.map((field) => [field, params.get(field) ?? ""])) as Record<Field, string>);
  const request = new URLSearchParams(params);
  request.set("dateBasis", "event");
  const result = useQuery({ queryKey: ["reports", me?.id, "payment-refund-activity", request.toString()],
    queryFn: ({ signal }) => getReport<PaymentRefundActivityRow>(
      "payment-refund-activity", request, signal), enabled: Boolean(me), retry: false });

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
  return <section aria-labelledby="activity-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="activity-title">حركة السداد والاسترداد</h1>
    <p>تُحتسب المبالغ حسب وقت تأكيد السداد أو الاسترداد الفعلي. المنفذ هو من أكد الحركة، وليس منشئ الطلب. يبقى سداد سبتمبر في سبتمبر حتى بعد استرداد أكتوبر، وقد يكون صافي فترة الاسترداد سالباً.</p>
    <form onSubmit={submit} className="form-grid">
      {fields.map((field) => <label key={field}>{labels[field]}
        {field === "eventType" ? <select value={draft.eventType} onChange={(event) =>
          setDraft({ ...draft, eventType: event.target.value })}>
          <option value="">الكل</option><option value="PAYMENT">سداد</option>
          <option value="REFUND">استرداد</option>
        </select> : <input type={field === "from" || field === "to" ? "date" : "text"}
          value={draft[field]} onChange={(event) => setDraft({ ...draft, [field]: event.target.value })} />}
      </label>)}
      <button type="submit">تطبيق عوامل التصفية</button>
    </form>
    {result.isPending && <p>جارٍ تحميل التقرير…</p>}
    {result.isError && <p role="alert">{result.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}. عدد الحركات: {data.totalElements}.</p>
      <dl><dt>إجمالي المقبوضات الأصلية</dt><dd><SarAmount value={String(data.totals.grossCollections)} /></dd>
        <dt>الاستردادات المسجلة</dt><dd><SarAmount value={String(data.totals.refundOutflow)} /></dd>
        <dt>صافي الحركة</dt><dd><SarAmount value={String(data.totals.netCollections)} /></dd></dl>
      <div className="table-wrap"><table><thead><tr><th>رقم الطلب</th><th>نوع الحركة</th>
        <th>وقت الحركة</th><th>منفذ التأكيد</th><th>المبلغ الأصلي</th><th>أثر الحركة</th>
      </tr></thead><tbody>{data.rows.map((row) => <tr key={row.id}>
        <td><Link to={`/orders/${row.orderId}`}>{row.orderNumber}</Link></td>
        <td>{row.eventType === "PAYMENT" ? "سداد" : "استرداد"}</td>
        <td>{formatRiyadhDateTime(row.occurredAt)}</td><td>{row.actor}</td>
        <td><SarAmount value={row.gross} /></td><td><SarAmount value={row.signedGross} /></td>
      </tr>)}</tbody></table></div>
      {data.totalElements === 0 && <p>لا توجد حركات مطابقة.</p>}
      <nav aria-label="صفحات التقرير"><button type="button" disabled={data.page === 0}
        onClick={() => page(data.page - 1)}>السابق</button>
        <span>الصفحة {data.page + 1}</span>
        <button type="button" disabled={(data.page + 1) * data.size >= data.totalElements}
          onClick={() => page(data.page + 1)}>التالي</button></nav>
    </>}
  </section>;
}
