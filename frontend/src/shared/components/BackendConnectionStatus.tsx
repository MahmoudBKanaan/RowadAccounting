import { useConnectionState, type ConnectionState } from "../api/connection";
import "./backend-connection-status.css";

const labels: Record<ConnectionState, string> = {
  checking: "جارٍ التحقق من الخادم",
  online: "الخادم متصل",
  offline: "الخادم غير متصل",
  degraded: "الخادم متعثر",
  maintenance: "الخادم في الصيانة",
};

/** Reflects the same authenticated API state that gates writes elsewhere. */
export function BackendConnectionStatus() {
  const state = useConnectionState();
  return <div className={`backend-status backend-status--${state}`}
    role="status" aria-live="polite" aria-label={`حالة الاتصال: ${labels[state]}`}>
    <span className="backend-status__dot" aria-hidden="true" />
    <span>{labels[state]}</span>
  </div>;
}
