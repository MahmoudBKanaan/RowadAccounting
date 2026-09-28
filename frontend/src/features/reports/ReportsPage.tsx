import { useEffect, useRef, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { AccessDeniedPage } from "../../app/routeGuards";
import { SarAmount } from "../../shared/format/identifiers";
import { getReport, type ReportResult } from "./reportsApi";
import { ReportChart } from "./ReportChart";
import { ReportExportButton } from "./ReportExportButton";
import { ReportFilters } from "./ReportFilters";
import { ReportTable } from "./ReportTable";
import { navigationFilters, reportConfig, reportConfigs, reportInitialFilters } from "./reportSchema";
import "./reports.css";

const moneyKey = /^(net|vat|gross|discount|paidTotal|currentlyPaid|recordedRefunds|.*(?:Value|Balance|Collections|Outflow|Net|Vat|Gross))$/;

export function ReportsPage() {
  return <section className="reports-page" aria-labelledby="reports-title">
    <h1 id="reports-title">التقارير والتحليلات</h1>
    <p>اختر تقريراً للاطلاع على عوامل التصفية والملخص والجدول والمخطط بالعربية.</p>
    <ul className="report-family-list">{reportConfigs.map((config) => <li key={config.key}>
      <Link to={`/reports/${config.key}`}>{config.label}</Link>
    </li>)}</ul>
  </section>;
}

export function ReportDetailPage() {
  const { type } = useParams();
  const config = reportConfig(type);
  const { me, refresh } = useSession();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const [checkedType, setCheckedType] = useState<string | null>(null);
  const initializedType = useRef<string | null>(null);

  useEffect(() => {
    let active = true;
    setCheckedType(null);
    void refresh().then(() => { if (active) setCheckedType(type ?? null); });
    return () => { active = false; };
  }, [type, refresh]);

  useEffect(() => {
    if (!config || initializedType.current === config.key) return;
    initializedType.current = config.key;
    const next = reportInitialFilters(config, params);
    if (next.toString() !== params.toString()) setParams(next, { replace: true });
  }, [config, params, setParams]);

  const request = new URLSearchParams(params);
  const hasBasis = Boolean(config && request.has("dateBasis")
    && config.dateBases.some(([key]) => key === request.get("dateBasis")));
  const allowed = Boolean(me?.permissions.includes("reports.read"));
  const ready = Boolean(config && allowed && checkedType === type && hasBasis);
  const query = useQuery({ queryKey: ["reports", me?.id, type, request.toString()],
    queryFn: ({ signal }) => getReport<Record<string, unknown>>(config!.key, request, signal),
    enabled: ready, retry: false });
  const data = ready ? query.data : undefined;

  if (!config) return <section role="alert"><h1>تقرير غير معروف</h1>
    <Link to="/reports">العودة إلى التقارير</Link></section>;
  if (!allowed) return <AccessDeniedPage />;

  function changeType(nextType: string) {
    const target = reportConfig(nextType);
    if (!target || !me?.permissions.includes("reports.read")) return;
    const next = navigationFilters(params, target);
    navigate(`/reports/${target.key}${next.size ? `?${next}` : ""}`);
  }

  function page(number: number) {
    const next = new URLSearchParams(params);
    next.set("page", String(number));
    setParams(next);
  }

  return <section className="reports-page" aria-labelledby="report-title">
    <Link to="/reports">العودة إلى التقارير</Link>
    <div className="report-heading"><div><h1 id="report-title">{config.label}</h1><p>{config.note}</p></div>
      <label>نوع التقرير<select value={config.key} onChange={(event) => changeType(event.target.value)}>
        {reportConfigs.map((entry) => <option key={entry.key} value={entry.key}>{entry.label}</option>)}
      </select></label></div>
    <ReportExportButton key={`${me?.id ?? "guest"}:${config.key}`} config={config}
      params={params} data={data} accountId={me?.id}
      canExport={Boolean(me?.permissions.includes("reports.export"))} />
    <ReportFilters key={config.key} config={config} params={params} onApply={setParams} />
    {config.key === "internal-vat" && !hasBasis &&
      <p>اختر تاريخ إصدار الفاتورة أو تاريخ الحركة صراحةً لعرض الملخص.</p>}
    {hasBasis && checkedType !== type && <p role="status">جارٍ التحقق من صلاحية التقرير…</p>}
    {ready && query.isPending && <p role="status">جارٍ تحميل التقرير…</p>}
    {ready && query.isError && <p role="alert">{query.error.message}</p>}
    {data && <ReportContent config={config} data={data} onPage={page} />}
  </section>;
}

function ReportContent({ config, data, onPage }: { config: NonNullable<ReturnType<typeof reportConfig>>;
  data: ReportResult<Record<string, unknown>>; onPage: (page: number) => void }) {
  const count = config.key === "current-financial-position"
    ? Number(data.totals.orderCount ?? 0)
    : config.key === "internal-vat" ? data.dateBasis === "event"
      ? Number(data.totals.paidCount ?? 0) + Number(data.totals.refundedCount ?? 0)
      : Number(data.totals.issuedCount ?? 0)
      : config.key === "task-overview" ? Number(data.totals.distinctTaskCount ?? 0)
        : data.totalElements;
  return <div className="report-results">
    <p>أساس التاريخ: {data.dateBasisLabel}. عدد {config.key === "current-financial-position"
      ? "الطلبات" : config.key === "internal-vat"
        ? data.dateBasis === "event" ? "حركات السداد والاسترداد" : "الفواتير في المجموعة"
        : config.key === "task-overview" ? "المهام المميزة" : "السجلات أو المجموعات"}: {count}.</p>
    <dl className="report-filter-meaning">{Object.entries(data.filterDescription).map(([label, value]) =>
      <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
    <div className="report-summary">{data.summaries.map((summary) =>
      <div className="report-summary__card" key={summary.key}>
        <h2>{summary.label}</h2><strong>{summaryValue(summary.key, data.totals[summary.key])}</strong>
      </div>)}</div>
    {count === 0 && <p className="report-empty">لا توجد نتائج مطابقة لعوامل التصفية.</p>}
    <ReportChart keys={config.chart} summaries={data.summaries} totals={data.totals} />
    {config.key === "task-overview" && <TaskGroups totals={data.totals} />}
    <ReportTable type={config.key} columns={data.columns} rows={data.rows} />
    {data.totalElements > data.size && <nav aria-label="صفحات التقرير" className="report-pagination">
      <button type="button" disabled={data.page === 0} onClick={() => onPage(data.page - 1)}>السابق</button>
      <span>الصفحة {data.page + 1} من {Math.ceil(data.totalElements / data.size)}</span>
      <button type="button" disabled={(data.page + 1) * data.size >= data.totalElements}
        onClick={() => onPage(data.page + 1)}>التالي</button>
    </nav>}
  </div>;
}

function TaskGroups({ totals }: { totals: Record<string, unknown> }) {
  const groups = [["byCreator", "حسب المنشئ"],
    ["byOption", "حسب خيار التطبيق — مجموعات متداخلة وغير قابلة للجمع"],
    ["failedReasons", "أسباب الفشل"]] as const;
  return <div className="report-groups">{groups.map(([key, title]) => {
    const entries = Array.isArray(totals[key]) ? totals[key] as Array<{ key: string;
      label: string; count: number }> : [];
    return <section key={key}><h2>{title}</h2>{entries.length
      ? <ul>{entries.map((entry) => <li key={entry.key}>{entry.label}: {entry.count}</li>)}</ul>
      : <p>لا توجد بيانات.</p>}</section>;
  })}</div>;
}

function summaryValue(key: string, value: unknown) {
  if (value && typeof value === "object" && !Array.isArray(value)) {
    const groups = Object.entries(value as Record<string, unknown>);
    return groups.length ? groups.map(([unit, count]) => `${String(count)} ${unit}`).join("، ") : "—";
  }
  if (value === null || value === undefined) return "—";
  if (moneyKey.test(key)) return <SarAmount value={String(value)} />;
  return String(value);
}
