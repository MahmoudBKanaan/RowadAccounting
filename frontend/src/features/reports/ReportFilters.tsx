import { useState, type FormEvent } from "react";
import type { ReportConfig } from "./reportSchema";

function validDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value;
}

export function ReportFilters({ config, params, onApply }: {
  config: ReportConfig; params: URLSearchParams; onApply: (next: URLSearchParams) => void;
}) {
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const next = new URLSearchParams();
    for (const [key, value] of values) {
      if (typeof value === "string" && value.trim()) next.set(key, value.trim());
    }
    if (!config.dateBases.some(([key]) => key === next.get("dateBasis"))) {
      setError("اختر أساس التاريخ قبل عرض التقرير."); return;
    }
    for (const key of ["from", "to", ...config.filters.filter((filter) =>
      filter.type === "date").map((filter) => filter.key)]) {
      const value = next.get(key);
      if (value && !validDate(value)) {
        setError("أدخل تاريخاً صحيحاً بصيغة سنة-شهر-يوم، مثل 2026-09-23."); return;
      }
    }
    if (next.has("from") && next.has("to") && next.get("from")! > next.get("to")!) {
      setError("نهاية الفترة تسبق بدايتها."); return;
    }
    setError("");
    next.set("page", "0");
    onApply(next);
  }
  const basis = params.get("dateBasis") ?? (config.key === "internal-vat"
    ? "" : config.dateBases[0][0]);
  return <form key={`${config.key}:${params.toString()}`} className="form-grid" noValidate
    onSubmit={submit}>
    <label>أساس التاريخ<select name="dateBasis" defaultValue={basis}>
      {config.key === "internal-vat" && <option value="">اختر أساس التاريخ</option>}
      {config.dateBases.map(([key, label]) => <option key={key} value={key}>{label}</option>)}
    </select></label>
    <label>من تاريخ<input name="from" type="text" inputMode="numeric" dir="ltr"
      placeholder="2026-09-23" defaultValue={params.get("from") ?? ""} /></label>
    <label>إلى تاريخ<input name="to" type="text" inputMode="numeric" dir="ltr"
      placeholder="2026-09-23" defaultValue={params.get("to") ?? ""} /></label>
    {config.filters.map((filter) => <label key={filter.key}>{filter.label}
      {filter.type === "select" ? <select name={filter.key}
        defaultValue={params.get(filter.key) ?? ""}>
        <option value="">الكل</option>
        {filter.options?.map(([key, label]) => <option key={key} value={key}>{label}</option>)}
      </select> : <input name={filter.key} type="text"
        inputMode={filter.type === "date" ? "numeric" : undefined}
        dir={filter.type === "date" ? "ltr" : undefined}
        placeholder={filter.type === "date" ? "2026-09-23" : undefined}
        defaultValue={params.get(filter.key) ?? ""} />}
    </label>)}
    {error && <p className="form-grid__error" role="alert">{error}</p>}
    <button type="submit">تطبيق عوامل التصفية</button>
  </form>;
}
