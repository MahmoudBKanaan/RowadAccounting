import { useState, type ReactNode } from "react";
import { NavLink, Outlet, useNavigate } from "react-router";
import { BrandLogo } from "../shared/assets/BrandLogo";
import { ar } from "../shared/i18n/ar";
import { useSession } from "./SessionProvider";
import { navigationFor } from "./session";
import { ConnectionBanner, EventConnectionStatus } from "../shared/components/ConnectionBanner";
import { SystemStatusBanner } from "../shared/components/SystemStatusBanner";
import { BackendConnectionStatus } from "../shared/components/BackendConnectionStatus";

function NavigationIcon({ name }: { name: string }) {
  const paths: Record<string, ReactNode> = {
    home: <path d="M12 2 2 10h2v11h6v-7h4v7h6V10h2L12 2Z" />,
    orders: <path d="M5 2h14v20l-3.5-2-3.5 2-3.5-2L5 22V2Zm3 6v2h8V8H8Zm0 4v2h8v-2H8Z" fillRule="evenodd" />,
    paymentTracking: <><path d="M3 5h18v2H3V5Zm2 5h14v11H5V10Zm3 3v2h8v-2H8Zm0 4v2h5v-2H8Z" fillRule="evenodd" /><circle cx="18" cy="17" r="4" /></>,
    review: <path d="M12 2 3 5v6c0 5.6 3.2 9.4 9 12 5.8-2.6 9-6.4 9-12V5l-9-3Zm-1.2 14.4-3.3-3.3 1.4-1.4 1.9 1.9 4.3-4.3 1.4 1.4-5.7 5.7Z" />,
    complaints: <path d="M4 3h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H8l-5 3V5a2 2 0 0 1 1-2Zm3 4v2h10V7H7Zm0 4v2h8v-2H7Z" />,
    tasks: <path d="M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm5.7 13.6 6.5-7.2-1.5-1.3-5.1 5.6-2.3-2.2-1.4 1.4 3.8 3.7Z" fillRule="evenodd" />,
    reports: <path d="M3 20h18v2H3v-2Zm2-8h3v7H5v-7Zm5-9h3v16h-3V3Zm5 6h3v10h-3V9Z" />,
    catalog: <><rect x="3" y="3" width="8" height="8" rx="2" /><rect x="13" y="3" width="8" height="8" rx="2" /><rect x="3" y="13" width="8" height="8" rx="2" /><rect x="13" y="13" width="8" height="8" rx="2" /></>,
    company: <path d="M12 2 3 6v16h18V6l-9-4Zm-4 8h2v2H8v-2Zm6 0h2v2h-2v-2Zm-6 4h2v2H8v-2Zm6 0h2v2h-2v-2Zm-3 4h2v4h-2v-4Z" fillRule="evenodd" />,
    operations: <path d="M2 11h4l2.8-5.5 4.1 10 2.2-4.5H22v2h-5.6l-3.7 7-4.1-10L7.2 13H2v-2ZM4 21h16v2H4v-2Z" />,
    audit: <path d="M5 2h11l4 4v16H5a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2Zm2 7v2h10V9H7Zm0 4v2h10v-2H7Zm0 4v2h7v-2H7Z" />,
    users: <><circle cx="9" cy="8" r="3.5" /><path d="M2 20v-1a7 7 0 0 1 14 0v1H2Zm15-15a3 3 0 0 1 0 6 4 4 0 0 1 0-6Zm1 9a5 5 0 0 1 4 5v1h-4v-1a9 9 0 0 0-1.5-5H18Z" /></>,
    roles: <><circle cx="7" cy="7" r="4" fill="none" stroke="currentColor" strokeWidth="2.5" /><path d="m10 10 11 11m-5-5 3-3m-6 0 3-3" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" /></>,
    account: <><circle cx="12" cy="8" r="4" /><path d="M3 22a9 9 0 0 1 18 0H3Z" /></>,
  };
  return <svg className="navigation__icon" viewBox="0 0 24 24" fill="currentColor"
    aria-hidden="true">{paths[name] ?? paths.home}</svg>;
}

/** Authenticated RTL shell. The header keeps the supplied mark visible on every route. */
export function Layout() {
  const { me, logOut } = useSession();
  const navigate = useNavigate();
  const [logoutError, setLogoutError] = useState("");
  const [sidebarExpanded, setSidebarExpanded] = useState(false);
  if (!me) return null;

  async function signOut() {
    setLogoutError("");
    try { await logOut(); navigate("/login", { replace: true }); }
    catch { setLogoutError("تعذر تسجيل الخروج من الخادم. تحقق من الاتصال وحاول مرة أخرى."); }
  }

  return <div className={`app-shell app-shell--${sidebarExpanded ? "expanded" : "collapsed"}`} lang="ar" dir="rtl">
    <aside id="app-sidebar" className="sidebar" aria-label="التنقل الرئيسي">
      <div className="sidebar__header">
        <div className="brand">
          <span className="brand__name">رواد</span>
          <span className="brand__description">نظام الإدارة المحلي</span>
        </div>
        <button type="button" className="sidebar__toggle"
          aria-label={sidebarExpanded ? "طي القائمة الجانبية" : "توسيع القائمة الجانبية"}
          title={sidebarExpanded ? "طي القائمة الجانبية" : "توسيع القائمة الجانبية"}
          aria-controls="app-sidebar" aria-expanded={sidebarExpanded}
          onClick={() => setSidebarExpanded((expanded) => !expanded)}>
          <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
            <rect x="4" y="6" width="16" height="2" rx="1" />
            <rect x="4" y="11" width="16" height="2" rx="1" />
            <rect x="4" y="16" width="16" height="2" rx="1" />
          </svg>
        </button>
      </div>
      <nav className="navigation" aria-label="الأقسام">
        <p className="navigation__label">مساحة العمل</p>
        {navigationFor(me).map((item) => item.available && item.to
          ? <NavLink key={item.key} to={item.to} end={item.to === "/"}
              title={!sidebarExpanded ? item.label : undefined} aria-label={item.label}
              className={({ isActive }) =>
                `navigation__item${isActive ? " navigation__item--active" : ""}`}>
              <NavigationIcon name={item.key} /><span className="navigation__text">{item.label}</span></NavLink>
          : <span key={item.key} className="navigation__item navigation__item--disabled"
              aria-disabled="true" title={item.reason ?? "قيد التطوير"}>
              <NavigationIcon name={item.key} /><span className="navigation__text">{item.label}</span>
              <span className="navigation__soon">لاحقاً</span></span>)}
        <NavLink to="/account" className={({ isActive }) =>
          `navigation__item${isActive ? " navigation__item--active" : ""}`}
          title={!sidebarExpanded ? ar.navigation.account : undefined} aria-label={ar.navigation.account}>
          <NavigationIcon name="account" /><span className="navigation__text">{ar.navigation.account}</span></NavLink>
    </nav><p className="sidebar__note">تظهر الأقسام بحسب صلاحيات حسابك.</p>
    </aside>
    <div className="workspace"><header className="topbar"><div className="topbar__brand">
      <BrandLogo className="topbar__logo" /></div>
      <div className="topbar__actions">
        <BackendConnectionStatus />
        <div className="topbar__user" role="group" aria-label="المستخدم الحالي">
          <div className="topbar__identity"><strong>{me.displayName}</strong></div>
        </div>
        <button type="button" className="topbar__logout" onClick={signOut}>تسجيل الخروج</button></div>
    </header><main className="content">
      <ConnectionBanner />
      <SystemStatusBanner />
      <EventConnectionStatus />
      {logoutError && <p className="auth-error" role="alert">{logoutError}</p>}
      <Outlet />
    </main></div>
  </div>;
}
