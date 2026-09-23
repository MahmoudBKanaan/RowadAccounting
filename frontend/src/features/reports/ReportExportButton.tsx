import { useRef, useState } from "react";
import { CommandIntent, type CommandState } from "../../shared/api/commands";
import type { ReportResult } from "./reportsApi";
import { exportFilters, reportJobCommand, type ReportJobCreated } from "./reportJobsApi";
import { ReportJobStatus, type ExportContext } from "./ReportJobStatus";
import type { ReportConfig } from "./reportSchema";

export function ReportExportButton({ config, params, data, accountId, canExport }: {
  config: ReportConfig; params: URLSearchParams;
  data: ReportResult<Record<string, unknown>> | undefined;
  accountId: string | undefined; canExport: boolean;
}) {
  const [command, setCommand] = useState<CommandState<ReportJobCreated> | null>(null);
  const [job, setJob] = useState<{ id: string; context: ExportContext } | null>(null);
  const [jobState, setJobState] = useState<string | null>(null);
  const intent = useRef<CommandIntent<ReportJobCreated> | null>(null);
  const context = useRef<ExportContext | null>(null);
  const busy = command?.kind === "sending"
    || (job !== null && ["PENDING", "RUNNING", "RETRY"].includes(jobState ?? "PENDING"));
  const uncertain = command?.kind === "uncertain";
  const enabled = Boolean(accountId && canExport && (uncertain || (data && !busy)));

  async function submit() {
    if (!enabled) return;
    let current = intent.current;
    if (!uncertain) {
      if (!data) return;
      const filters = exportFilters(params);
      if (!filters.dateBasis || !config.dateBases.some(([key]) => key === filters.dateBasis)) return;
      current = new CommandIntent<ReportJobCreated>(reportJobCommand(config.key, filters));
      intent.current = current;
      const description = { ...data.filterDescription };
      if (filters.from) description["من تاريخ"] = filters.from;
      if (filters.to) description["إلى تاريخ"] = filters.to;
      context.current = { reportLabel: config.label, dateBasisLabel: data.dateBasisLabel,
        filters: description, asOf: "", rowCount: data.totalElements };
    }
    if (!current) return;
    const pending = uncertain ? current.reconcile() : current.submit();
    setCommand(current.state);
    const result = await pending;
    setCommand(result);
    if (result.kind === "confirmed" && context.current) {
      setJob({ id: result.result.id, context: { ...context.current,
        asOf: result.result.asOf, rowCount: result.result.rowCount } });
      setJobState("PENDING");
      intent.current = null;
    }
  }

  return <div className="report-export">
    <button type="button" disabled={!enabled} onClick={() => void submit()}>
      {uncertain ? "التحقق من طلب التصدير" : command?.kind === "sending"
        ? "جارٍ إرسال طلب التصدير…" : "تصدير PDF"}</button>
    {!canExport && <span>التصدير يتطلب صلاحية تصدير التقارير.</span>}
    {canExport && !data && <span>حمّل التقرير بعوامل تصفية صالحة قبل التصدير.</span>}
    {canExport && data && <span>يشمل التصدير جميع الصفوف المطابقة. قد يصل الملف PDF أو ZIP عند تعدد الأجزاء.</span>}
    {command && ["unsubmitted", "uncertain", "conflict", "rejected"].includes(command.kind)
      && <p role="alert">{"message" in command ? command.message : "تعذر إنشاء طلب التصدير."}</p>}
    {job && accountId && canExport && <ReportJobStatus id={job.id} accountId={accountId}
      context={job.context} onStateChange={setJobState} />}
  </div>;
}
