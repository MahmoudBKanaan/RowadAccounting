import { Link } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { navigationFor, hasGrant } from "../../app/session";
import { hasAnyGrant, routeGrants } from "../../app/routePolicy";
import "./dashboard.css";

/** No aggregate or queue query exists yet, so no amount/count is rendered. */
export function DashboardPage() {
  const { me } = useSession();
  if (!me) return null;
  const technician = hasGrant(me, "tasks.start")
    && !hasAnyGrant(me.permissions, routeGrants.ordersRead);
  const manager = me.protectedManager;
  const roleLine = technician ? "مساحة مهام الفني" : manager
    ? "مساحة الإدارة" : "مساحة العمل";
  const description = technician
    ? "ستظهر قائمة المهام المسموح بها بعد تفعيل واجهة المهام. لا تُعرض هنا بيانات طلبات أو مبالغ أو تقارير."
    : "تظهر الأقسام المسموح بها لحسابك. لم تُفعّل ملخصات الطلبات والمهام بعد، ولا تُعرض أرقام تقديرية.";
  const available = navigationFor(me).filter((item) => item.available && item.key !== "home");
  return <>
    <section className="intro" aria-labelledby="page-title"><div className="intro__content">
      <p className="eyebrow">{roleLine}</p>
      <h1 id="page-title">مرحباً، {me.displayName}</h1>
      <p className="intro__description">{description}</p>
    </div><div className="intro__panel" aria-label="حالة الإعداد">
      <span className="intro__panel-label">حالة الإعداد</span>
      <strong>نسخة تطوير محلية</strong><span>غير جاهزة للسجلات المالية الفعلية</span>
    </div></section>
    <section className="status-section" aria-labelledby="available-title"><div className="section-heading">
      <div><p className="eyebrow">حسب صلاحيات حسابك</p>
        <h2 id="available-title">الأقسام المتاحة</h2></div>
      <span className="status-pill">الملخصات الحية غير مفعلة</span>
    </div><div className="status-grid">
      {available.length ? available.map((item) => <article className="status-card" key={item.key}>
        <h3>{item.label}</h3><p>{["users", "roles"].includes(item.key)
          ? "يمكن فتح هذا القسم باستخدام حسابك الحالي."
          : "الصفحة التمهيدية متاحة؛ بيانات العمل لم تُفعّل بعد."}</p>
        <Link to={item.to ?? "/"} className="text-link">فتح القسم</Link>
      </article>) : <article className="status-card"><h3>لا توجد قوائم عمل مفعلة بعد</h3>
        <p>يمكنك مراجعة حسابك. ستظهر القوائم الجديدة بعد تنفيذها ومنحك صلاحيتها.</p></article>}
    </div></section>
  </>;
}

export function PendingScreen({ title, description }: { title: string; description: string }) {
  return <section className="pending-screen" aria-labelledby="pending-title">
    <p className="eyebrow">صفحة تمهيدية</p><h1 id="pending-title">{title}</h1>
    <p>{description}</p>
    <p className="pending-screen__warning" role="status">
      لم تُسترجع بيانات عمل لهذه الشاشة، ولا يمكن تنفيذ إجراء منها الآن.</p>
    <Link to="/" className="text-link">العودة إلى الرئيسية</Link>
  </section>;
}

export function PolicyBlockedScreen({ title }: { title: string }) {
  return <section className="pending-screen" aria-labelledby="policy-blocked-title">
    <p className="eyebrow">الوصول غير مفعّل</p><h1 id="policy-blocked-title">{title}</h1>
    <p>هذه الشاشة محجوبة حتى يعتمد مالك المشروع قاعدة الصلاحيات الخاصة بها.
      وجود الصلاحية في الحساب لا يفعّل بيانات هذه الصفحة أو واجهتها البرمجية.</p>
    <Link to="/" className="text-link">العودة إلى الرئيسية</Link>
  </section>;
}
