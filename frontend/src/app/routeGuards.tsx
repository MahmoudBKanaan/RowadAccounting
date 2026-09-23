import type { ReactNode } from "react";
import { Navigate, useLocation } from "react-router";
import { useSession } from "./SessionProvider";
import { safeReturnPath } from "./routePolicy";
import { BrandLogo } from "../shared/assets/BrandLogo";

function SessionLoading() {
  return <div className="auth-status"><BrandLogo className="auth-status__logo" />
    <p>جارٍ التحقق من الجلسة…</p></div>;
}

function ServiceUnavailable() {
  const { refresh } = useSession();
  return <section className="auth-card" role="alert"><BrandLogo className="auth-card__logo" />
    <h1>تعذر الاتصال بالنظام المحلي</h1>
    <p>تحقق من اتصال الشبكة المحلية ثم حاول مرة أخرى. لم تُعرض أي بيانات محمية.</p>
    <button type="button" onClick={() => { void refresh(); }}>إعادة المحاولة</button>
  </section>;
}

export function AccessDeniedPage() {
  return <section className="auth-card" role="alert"><h1>غير مصرح بالوصول</h1>
    <p>ليست لديك صلاحية لفتح هذه الصفحة. اطلب من مدير النظام مراجعة أدوارك إذا لزم.</p>
  </section>;
}

export function RequireSession({ children, grant, anyGrant, protectedManager = false }:
  { children: ReactNode; grant?: string; anyGrant?: readonly string[];
    protectedManager?: boolean }) {
  const { status, me } = useSession();
  const location = useLocation();
  if (status === "loading") return <SessionLoading />;
  if (status === "unavailable") return <ServiceUnavailable />;
  if (!me) return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  if (me.mustChangePassword) return <Navigate to="/change-password" replace />;
  if ((protectedManager && !me.protectedManager)
    || (grant && !me.permissions.includes(grant))
    || (anyGrant && !anyGrant.some((candidate) => me.permissions.includes(candidate)))) {
    return <AccessDeniedPage />;
  }
  return <>{children}</>;
}

export function GuestRoute({ children }: { children: ReactNode }) {
  const { status, me } = useSession();
  const location = useLocation();
  if (status === "loading") return <SessionLoading />;
  if (status === "unavailable") return <ServiceUnavailable />;
  if (me?.mustChangePassword) return <Navigate to="/change-password" replace />;
  if (me) {
    const desired = (location.state as { from?: string } | null)?.from;
    return <Navigate to={safeReturnPath(desired)} replace />;
  }
  return <>{children}</>;
}

export function ForcedPasswordRoute({ children }: { children: ReactNode }) {
  const { status, me } = useSession();
  if (status === "loading") return <SessionLoading />;
  if (status === "unavailable") return <ServiceUnavailable />;
  if (!me) return <Navigate to="/login" replace />;
  if (!me.mustChangePassword) return <Navigate to="/" replace />;
  return <>{children}</>;
}
