import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { apiRequest } from "../api/client";
import { reportIdentityAvailability } from "../api/connection";
import "./connection.css";

type Notice = {
  maintenanceActive: boolean;
  storageLevel: "NORMAL" | "WARNING" | "CRITICAL" | "BLOCKED";
  storageMessageAr: string;
  clockAnomalyCode: string;
  hostStatusAvailability: string;
  hostClockState: string;
};

const clockWarnings: Record<string, string> = {
  HOST_CLOCK_BACKWARDS: "رجعت ساعة الخادم المحلي إلى الخلف. راجع الوقت مع المسؤول.",
  HOST_CLOCK_JUMP: "تغيّرت ساعة الخادم المحلي فجأة. راجع الوقت مع المسؤول.",
  APP_DATABASE_CLOCK_SKEW: "يوجد فرق بين ساعة التطبيق وقاعدة البيانات. راجع الوقت مع المسؤول.",
  TASK_END_BEFORE_START: "رُصد تسلسل زمني غير صحيح لمهمة. راجع الوقت مع المسؤول.",
};

export function SystemStatusBanner() {
  const { me } = useSession();
  const query = useQuery({ queryKey: ["system-notices", me?.id], enabled: Boolean(me),
    queryFn: async ({ signal }) => {
      const notice = await apiRequest<Notice>("/api/v1/system/notices", {
        signal, activity: "background" });
      reportIdentityAvailability(notice.maintenanceActive);
      return notice;
    }, retry: false, refetchInterval: 60_000 });
  const notice = query.data;
  if (query.isError || !notice) return null;
  const warnings = [
    notice.storageLevel !== "NORMAL" ? notice.storageMessageAr : "",
    clockWarnings[notice.clockAnomalyCode] ?? "",
    notice.hostClockState === "DRIFT" || notice.hostClockState === "BACKWARDS"
      ? "أظهر فحص المضيف مشكلة في الساعة. راجع المسؤول قبل الاعتماد على أوقات جديدة." : "",
    notice.hostStatusAvailability === "STALE" || notice.hostStatusAvailability === "UNAVAILABLE"
      ? "فحص سعة المضيف غير موثوق الآن؛ رُفض رفع الملفات الجديدة حمايةً للمساحة المحجوزة." : "",
  ].filter(Boolean);
  if (warnings.length === 0) return null;
  return <div className="connection-banner connection-banner--degraded" role="alert">
    <span aria-hidden="true">⚠</span><span>{warnings.join(" ")}</span>
  </div>;
}
