import { useQuery } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { getReport, type ReportCountGroup, type TaskOverviewRow } from "./reportsApi";

const states: Record<TaskOverviewRow["status"], string> = {
  CREATED: "جديدة", IN_PROGRESS: "قيد التنفيذ", COMPLETED: "مكتملة", FAILED: "فاشلة",
};
const options = [
  ["CLEAR_ACRYLIC", "أكريليك شفاف"], ["METAL_BOARD", "لوح معدني"],
  ["CUSTOMER_WALL", "جدار العميل"], ["VINYL_BOARD", "لوح فينيل"],
  ["FOREX", "فوركس"], ["WHITE_ACRYLIC", "أكريليك أبيض"],
  ["BLACK_ACRYLIC", "أكريليك أسود"],
];

export function TaskOverviewPage() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const query = useQuery({ queryKey: ["reports", me?.id, "task-overview", params.toString()],
    queryFn: ({ signal }) => getReport<TaskOverviewRow>("task-overview", params, signal),
    enabled: Boolean(me), retry: false });
  const data = query.data;
  const totals = data?.totals;
  const groups = (key: string) => (totals?.[key] ?? []) as ReportCountGroup[];
  function page(number: number) {
    const next = new URLSearchParams(params);
    next.set("page", String(number));
    setParams(next);
  }
  return <section aria-labelledby="task-report-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <h1 id="task-report-title">نظرة عامة على المهام</h1>
    <p>تُحسب كل مهمة مرة واحدة في الإجمالي. مجموعات خيارات التطبيق متداخلة وغير قابلة للجمع.</p>
    <form key={params.toString()} className="form-grid" onSubmit={(event) => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      const next = new URLSearchParams();
      for (const [key, value] of form) if (String(value).trim()) next.set(key, String(value).trim());
      setParams(next);
    }}>
      <label>أساس التاريخ<select name="dateBasis" defaultValue={params.get("dateBasis") ?? "creation"}>
        <option value="creation">تاريخ الإنشاء</option><option value="start">تاريخ البدء</option>
        <option value="finish">تاريخ الانتهاء</option></select></label>
      <label>من تاريخ<input name="from" type="date" defaultValue={params.get("from") ?? ""} /></label>
      <label>إلى تاريخ<input name="to" type="date" defaultValue={params.get("to") ?? ""} /></label>
      <label>الحالة<select name="status" defaultValue={params.get("status") ?? ""}>
        <option value="">الكل</option>{Object.entries(states).map(([key, label]) =>
          <option key={key} value={key}>{label}</option>)}</select></label>
      <label>معرّف المنشئ<input name="creatorId" defaultValue={params.get("creatorId") ?? ""} /></label>
      <label>معرّف الفني<input name="technicianId" defaultValue={params.get("technicianId") ?? ""} /></label>
      <label>خيار التطبيق<select name="option" defaultValue={params.get("option") ?? ""}>
        <option value="">الكل</option>{options.map(([code, label]) =>
          <option key={code} value={code}>{label}</option>)}</select></label>
      <button type="submit">تطبيق عوامل التصفية</button>
    </form>
    {query.isPending && <p>جارٍ تحميل التقرير…</p>}
    {query.isError && <p role="alert">{query.error.message}</p>}
    {data && <>
      <p>أساس التاريخ: {data.dateBasisLabel}</p>
      <dl>{Object.entries(data.filterDescription).map(([label, value]) =>
        <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
      <dl><dt>المهام المميزة</dt><dd>{String(totals?.distinctTaskCount)}</dd>
        <dt>الجديدة</dt><dd>{String(totals?.createdCount)}</dd>
        <dt>قيد التنفيذ</dt><dd>{String(totals?.inProgressCount)}</dd>
        <dt>المكتملة</dt><dd>{String(totals?.completedCount)}</dd>
        <dt>الفاشلة</dt><dd>{String(totals?.failedCount)}</dd></dl>
      <Group title="حسب المنشئ" items={groups("byCreator")} />
      <Group title="حسب خيار التطبيق — مجموعات متداخلة وغير قابلة للجمع" items={groups("byOption")} />
      <Group title="أسباب الفشل" items={groups("failedReasons")} />
      <div className="table-wrap"><table><thead><tr><th>المهمة</th><th>الحالة</th>
        <th>المنشئ</th><th>الفني</th><th>خيارات التطبيق</th><th>سبب الفشل</th>
        <th>الإنشاء</th><th>البدء</th><th>الانتهاء</th><th>الانتظار (ث)</th>
        <th>التنفيذ (ث)</th></tr></thead><tbody>{data.rows.map((row) =>
        <tr key={row.id}><td><Link to={`/tasks/${row.id}`}>{row.taskNumber}</Link></td>
          <td>{states[row.status]}</td><td>{row.creator}</td><td>{row.technician ?? "—"}</td>
          <td>{row.option ?? "—"}</td><td>{row.failureReason ?? "—"}</td>
          <td>{formatRiyadhDateTime(row.createdAt)}</td>
          <td>{row.startedAt ? formatRiyadhDateTime(row.startedAt) : "—"}</td>
          <td>{row.endedAt ? formatRiyadhDateTime(row.endedAt)
            : row.status === "IN_PROGRESS" ? "نشطة / لم تنتهِ" : "—"}</td>
          <td>{row.queueWaitSeconds ?? "—"}</td><td>{row.executionSeconds ?? "—"}</td>
        </tr>)}</tbody></table></div>
      {data.totalElements === 0 && <p>لا توجد مهام مطابقة.</p>}
      <nav aria-label="صفحات التقرير"><button type="button" disabled={data.page === 0}
        onClick={() => page(data.page - 1)}>السابق</button>
        <span>الصفحة {data.page + 1}</span>
        <button type="button" disabled={(data.page + 1) * data.size >= data.totalElements}
          onClick={() => page(data.page + 1)}>التالي</button></nav>
    </>}
  </section>;
}

function Group({ title, items }: { title: string; items: ReportCountGroup[] }) {
  return <section><h2>{title}</h2>{items.length === 0 ? <p>لا توجد بيانات.</p>
    : <ul>{items.map((item) => <li key={item.key}>{item.label}: {item.count}</li>)}</ul>}</section>;
}
