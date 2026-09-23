import { ar } from "../i18n/ar";
import "./components.css";

type Status = "pending_payment" | "paid" | "refunded" | "created" | "in_progress" |
  "completed" | "failed" | "active" | "inactive";

const statusMeta: Record<Status, { label: string; tone: string; icon: "clock" | "check" |
  "return" | "play" | "alert" | "pause" }> = {
  pending_payment: { label: ar.orderStatus.pendingPayment, tone: "warning", icon: "clock" },
  paid: { label: ar.orderStatus.paid, tone: "success", icon: "check" },
  refunded: { label: ar.orderStatus.refunded, tone: "neutral", icon: "return" },
  created: { label: ar.taskStatus.created, tone: "neutral", icon: "clock" },
  in_progress: { label: ar.taskStatus.inProgress, tone: "info", icon: "play" },
  completed: { label: ar.taskStatus.completed, tone: "success", icon: "check" },
  failed: { label: ar.taskStatus.failed, tone: "danger", icon: "alert" },
  active: { label: "نشط", tone: "success", icon: "check" },
  inactive: { label: "معطل", tone: "neutral", icon: "pause" },
};

function StatusIcon({ kind }: { kind: (typeof statusMeta)[Status]["icon"] }) {
  const paths = {
    clock: <><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></>,
    check: <path d="m4 12 5 5L20 6" />,
    return: <><path d="M8 4 4 8l4 4" /><path d="M4 8h10a6 6 0 1 1 0 12h-2" /></>,
    play: <path d="m8 5 10 7-10 7z" />,
    alert: <><circle cx="12" cy="12" r="9" /><path d="M12 7v6m0 4h.01" /></>,
    pause: <path d="M9 6v12m6-12v12" />,
  };
  return <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor"
    strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    {paths[kind]}</svg>;
}

export function StatusBadge({ status }: { status: Status }) {
  const meta = statusMeta[status];
  return <span className={`status-badge status-badge--${meta.tone}`}>
    <StatusIcon kind={meta.icon} /><span>{meta.label}</span>
  </span>;
}
