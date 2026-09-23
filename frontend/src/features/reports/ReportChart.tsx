import type { ReportField } from "./reportsApi";

/** Compact signed bars use only already-authorized report totals. */
export function ReportChart({ keys, summaries, totals }: { keys: readonly string[];
  summaries: ReportField[]; totals: Record<string, unknown> }) {
  const values = keys.map((key) => ({ key,
    label: summaries.find((field) => field.key === key)?.label ?? key,
    value: Number(totals[key] ?? 0) })).filter((entry) => Number.isFinite(entry.value));
  const largest = Math.max(1, ...values.map((entry) => Math.abs(entry.value)));
  return <section className="report-chart" aria-labelledby="report-chart-title">
    <h2 id="report-chart-title">مخطط الملخص</h2>
    <p>تُعرض الأرقام الدقيقة في بطاقات الملخص والجدول. الأعمدة للمقارنة فقط، وقد تمثل مقاييس مستقلة.</p>
    <ul>{values.map((entry) => <li key={entry.key}>
      <span>{entry.label}</span>
      <div className="report-chart__track" role="img"
        aria-label={`${entry.label}: ${entry.value.toLocaleString("ar-SA-u-nu-latn")}`}>
        <span className={entry.value < 0 ? "report-chart__bar report-chart__bar--negative"
          : "report-chart__bar"} style={{ width: `${Math.abs(entry.value) / largest * 100}%` }} />
      </div>
      <bdi dir="ltr">{entry.value.toLocaleString("ar-SA-u-nu-latn")}</bdi>
    </li>)}</ul>
  </section>;
}
