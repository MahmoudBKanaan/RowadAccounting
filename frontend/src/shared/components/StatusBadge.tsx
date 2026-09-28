import { ar } from "../i18n/ar";
import "./components.css";

type Status = "pending_payment" | "partially_paid" | "paid" | "refunded" | "created" | "in_progress" |
  "completed" | "failed" | "active" | "inactive";

const statusMeta: Record<Status, { label: string; tone: string; icon: "clock" | "check" |
  "return" | "play" | "alert" | "pause" }> = {
  pending_payment: { label: ar.orderStatus.pendingPayment, tone: "warning", icon: "clock" },
  partially_paid: { label: ar.orderStatus.partiallyPaid, tone: "info", icon: "clock" },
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
    clock: <path d="M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20Zm-1 4h2v5.4l3.5 2.1-1 1.7-4.5-2.7V6Z" fillRule="evenodd" />,
    check: <path d="m9.1 17.5-5.6-5.6 1.7-1.7 3.9 3.9 9.7-9.7 1.7 1.7-11.4 11.4Z" />,
    return: <path d="M8 3 2 9l6 6v-4h6a5 5 0 1 1 0 10h-2v-2h2a3 3 0 1 0 0-6H8v4l-6-6 6-6v-2Z" />,
    play: <path d="M7 4.5 20 12 7 19.5v-15Z" />,
    alert: <path d="M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20Zm-1 4h2v8h-2V6Zm0 10h2v2h-2v-2Z" fillRule="evenodd" />,
    pause: <><rect x="6" y="4" width="4" height="16" rx="1" /><rect x="14" y="4" width="4" height="16" rx="1" /></>,
  };
  return <svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true">
    {paths[kind]}</svg>;
}

export function StatusBadge({ status }: { status: Status }) {
  const meta = statusMeta[status];
  return <span className={`status-badge status-badge--${meta.tone}`}>
    <StatusIcon kind={meta.icon} /><span>{meta.label}</span>
  </span>;
}
