import { useQuery } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { getReport, type TechnicianActivityRow } from "./reportsApi";

export function TechnicianActivityPage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const query = useQuery({ queryKey: ["reports", me?.id, "technician-activity", params.toString()],
    queryFn: ({ signal }) => getReport<TechnicianActivityRow>("technician-activity", params, signal),
    enabled: Boolean(me), retry: false });
  const data = query.data;
  function page(number: number) {
    const next = new URLSearchParams(params);
    next.set("page", String(number));
    setParams(next);
  }
  return <section aria-labelledby="technician-report-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="technician-report-title">نشاط الفنيين</h1>
    <p>زمن الانتظار من إنشاء المهمة إلى بدء العمل. مدة التنفيذ من البدء إلى الانتهاء،
      وتُحسب للمكتملة والفاشلة فقط. لا تُعامل المهام النشطة كأنها انتهت في صفر ثانية.</p>
    <form key={params.toString()} className="form-grid" onSubmit={(event) => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      const next = new URLSearchParams();
      for (const [key, value] of form) if (String(value).trim()) next.set(key, String(value).trim());
      setParams(next);
    }}>
      <label>أساس التاريخ<select name="dateBasis" defaultValue={params.get("dateBasis") ?? "start"}>
        <option value="start">تاريخ البدء الفعلي</option>
        <option value="finish">تاريخ الانتهاء الفعلي</option></select></label>
      <label>من تاريخ<input name="from" type="date" defaultValue={params.get("from") ?? ""} /></label>
      <label>إلى تاريخ<input name="to" type="date" defaultValue={params.get("to") ?? ""} /></label>
      <label>معرّف الفني<input name="technicianId" defaultValue={params.get("technicianId") ?? ""} /></label>
      <label>النتيجة<select name="outcome" defaultValue={params.get("outcome") ?? ""}>
        <option value="">الكل</option><option value="COMPLETED">مكتملة</option>
        <option value="FAILED">فاشلة</option></select></label>
      <button type="submit">تطبيق عوامل التصفية</button>
    </form>
    {query.isPending && <p>جارٍ تحميل التقرير…</p>}
    {query.isError && <p role="alert">{query.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}. عند اختيار تاريخ الانتهاء، لا تدخل المهام التي لم تنتهِ في الفترة.</p>
      <dl>{Object.entries(data.filterDescription).map(([label, value]) =>
        <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
      <dl><dt>المهام المبدوءة</dt><dd>{String(data.totals.startedCount)}</dd>
        <dt>المكتملة</dt><dd>{String(data.totals.completedCount)}</dd>
        <dt>الفاشلة</dt><dd>{String(data.totals.failedCount)}</dd>
        <dt>النشطة</dt><dd>{String(data.totals.activeCount)}</dd></dl>
      <div className="table-wrap"><table><thead><tr><th>الفني</th>
        <th>المبدوءة</th><th>المكتملة</th><th>الفاشلة</th><th>النشطة</th>
        <th>متوسط الانتظار (ث)</th><th>متوسط التنفيذ (ث)</th>
        <th>وسيط التنفيذ (ث)</th></tr></thead><tbody>{data.rows.map((row) =>
        <tr key={row.technicianId}><td>{row.technician}</td><td>{row.startedCount}</td>
          <td>{row.completedCount}</td><td>{row.failedCount}</td><td>{row.activeCount}</td>
          <td>{row.meanQueueWait ?? "—"}</td><td>{row.meanDuration ?? "لا يوجد عمل منتهٍ"}</td>
          <td>{row.medianDuration ?? "لا يوجد عمل منتهٍ"}</td></tr>)}</tbody></table></div>
      {data.totalElements === 0 && <p>لا توجد مهام مطابقة للفترة المختارة.</p>}
      <nav aria-label="صفحات التقرير"><button type="button" disabled={data.page === 0}
        onClick={() => page(data.page - 1)}>السابق</button>
        <span>الصفحة {data.page + 1}</span>
        <button type="button" disabled={(data.page + 1) * data.size >= data.totalElements}
          onClick={() => page(data.page + 1)}>التالي</button></nav>
    </>}
  </section>;
}
