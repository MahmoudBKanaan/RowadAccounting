import { useSession } from "../../app/SessionProvider";
import { useConnectionState } from "../api/connection";
import { useEventTransport } from "../events/eventTransport";
import type { CommandState } from "../api/commands";
import "./connection.css";

export function ConnectionBanner() {
  const state = useConnectionState();
  const { refresh } = useSession();
  if (state === "online" || state === "checking") return null;
  return <div className={`connection-banner connection-banner--${state}`} role="alert">
    <span aria-hidden="true">{state === "maintenance" ? "🔒" : "⚠"}</span>
    <span>{state === "maintenance"
      ? "النظام في وضع الصيانة: القراءة متاحة، لكن الحفظ والعمليات متوقفة مؤقتاً."
      : state === "degraded"
        ? "الخادم المحلي يجيب، لكن إحدى خدماته غير متاحة مؤقتاً. تحقق من حالة الطلب قبل إعادته؛ الحفظ موقوف في هذه الصفحة حتى الفحص."
        : "انقطع الاتصال بالخادم المحلي. الحفظ متوقف؛ أي طلب سبق إرساله قد تكون نتيجته غير مؤكدة."}</span>
    <button type="button" onClick={() => { void refresh(); }}>فحص الاتصال</button>
  </div>;
}

/** Stream health is separate from API availability and mutation outcomes. */
export function EventConnectionStatus() {
  const transport = useEventTransport();
  const connection = useConnectionState();
  if (transport === "inactive" || connection === "offline") return null;
  const message = transport === "live"
    ? "التحديثات المباشرة متصلة."
    : transport === "polling"
      ? "التحديث المباشر غير متاح؛ تُحدّث البيانات المسموح بها كل ١٥ ثانية أثناء فتح الصفحة. قد تتأخر التنبيهات الصوتية."
      : transport === "reconnecting"
        ? "انقطع بث التحديثات المباشرة؛ جارٍ إعادة الاتصال."
        : "جارٍ ربط التحديثات المباشرة.";
  return <div className={`event-connection event-connection--${transport}`}
    role="status" aria-live="polite">{message}</div>;
}

export function CommandOutcomeNotice<T>({ state, onReconcile, onRefresh }:
  { state: CommandState<T>; onReconcile: () => void; onRefresh: () => void }) {
  if (state.kind === "ready" || state.kind === "sending" || state.kind === "confirmed") return null;
  return <div className="command-outcome" role="alert">
    <p>{state.message}</p>
    {state.kind === "uncertain" && <button type="button" onClick={onReconcile}>
      التحقق من نتيجة الطلب بالمفتاح نفسه</button>}
    {state.kind === "conflict" && <button type="button" onClick={onRefresh}>
      تحديث السجل</button>}
  </div>;
}
