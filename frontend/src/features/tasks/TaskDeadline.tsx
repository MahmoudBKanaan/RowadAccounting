import { useEffect, useState } from "react";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { deadlineLabel } from "./deadlineTime";

export function TaskDeadline({ deadline, active = true }: {
  deadline: string | null; active?: boolean;
}) {
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    if (!active || !deadline) return;
    const timer = window.setInterval(() => setNow(Date.now()), 30_000);
    return () => window.clearInterval(timer);
  }, [active, deadline]);
  if (!deadline) return <>لم تُحدد مهلة</>;
  const remaining = new Date(deadline).getTime() - now;
  const urgency = active && remaining < 0 ? " task-deadline--overdue"
    : active && remaining <= 3 * 60 * 60 * 1000 ? " task-deadline--soon" : "";
  return <span className={`task-deadline${urgency}`} title={formatRiyadhDateTime(deadline)}>
    {active ? deadlineLabel(deadline, now) : formatRiyadhDateTime(deadline)}
  </span>;
}
