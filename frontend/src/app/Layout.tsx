import { useState } from "react";
import { NavLink, Outlet, useNavigate } from "react-router";
import { brandAssets } from "../shared/assets/brand";
import { ar } from "../shared/i18n/ar";
import { useSession } from "./SessionProvider";
import { navigationFor } from "./session";
import { ConnectionBanner, EventConnectionStatus } from "../shared/components/ConnectionBanner";
import { SystemStatusBanner } from "../shared/components/SystemStatusBanner";
import { SoundActivation } from "../shared/notifications/SoundActivation";

/** Authenticated RTL shell. Text identity remains until original artwork is approved. */
export function Layout() {
  const { me, logOut } = useSession();
  const navigate = useNavigate();
  const [logoutError, setLogoutError] = useState("");
  if (!me) return null;

  async function signOut() {
    setLogoutError("");
    try { await logOut(); navigate("/login", { replace: true }); }
    catch { setLogoutError("تعذر تسجيل الخروج من الخادم. تحقق من الاتصال وحاول مرة أخرى."); }
  }

  return <div className="app-shell" lang="ar" dir="rtl">
    <aside className="sidebar" aria-label="التنقل الرئيسي">
      <div className="brand">
        {brandAssets.fullColor
          ? <img className="brand__logo" src={brandAssets.fullColor} alt={ar.app} />
          : <><span className="brand__name">رواد</span>
            <span className="brand__description">نظام الإدارة المحلي</span></>}
      </div>
      <nav className="navigation" aria-label="الأقسام">
        <p className="navigation__label">مساحة العمل</p>
        {navigationFor(me).map((item) => item.available && item.to
          ? <NavLink key={item.key} to={item.to} end={item.to === "/"}
              className={({ isActive }) =>
                `navigation__item${isActive ? " navigation__item--active" : ""}`}>
              <span className="navigation__dot" aria-hidden="true" />{item.label}</NavLink>
          : <span key={item.key} className="navigation__item navigation__item--disabled"
              aria-disabled="true" title={item.reason ?? "قيد التطوير"}>
              <span className="navigation__dot" aria-hidden="true" />{item.label}
              <span className="navigation__soon">لاحقاً</span></span>)}
        <NavLink to="/account" className={({ isActive }) =>
          `navigation__item${isActive ? " navigation__item--active" : ""}`}>
          <span className="navigation__dot" aria-hidden="true" />{ar.navigation.account}</NavLink>
    </nav><p className="sidebar__note">تظهر الأقسام بحسب صلاحيات حسابك.</p>
    </aside>
    <div className="workspace"><header className="topbar"><div className="topbar__identity">
      <span className="topbar__kicker">مساحة العمل</span><strong>{me.displayName}</strong></div>
      <div className="topbar__actions"><span className="topbar__environment">نسخة تطوير محلية</span>
        <button type="button" className="topbar__logout" onClick={signOut}>تسجيل الخروج</button></div>
    </header><main className="content">
      <ConnectionBanner />
      <SystemStatusBanner />
      <EventConnectionStatus />
      <SoundActivation me={me} />
      <div className="notice" role="status"><img src="/assets/icons/info.svg" alt="" aria-hidden="true" />
        <span>هذه نسخة اختبار محلية؛ استخدم بيانات تجريبية فقط.</span></div>
      {logoutError && <p className="auth-error" role="alert">{logoutError}</p>}
      <Outlet />
    </main></div>
  </div>;
}
