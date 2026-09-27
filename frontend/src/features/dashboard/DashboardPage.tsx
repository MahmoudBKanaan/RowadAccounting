import { Link } from "react-router";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { navigationFor } from "../../app/session";
import { formatMoney, sarSymbol } from "../../shared/format/money";
import { dashboardQueryKey, getDashboard } from "./dashboardApi";
import "./dashboard.css";

export function DashboardPage() {
  const { me } = useSession();
  const dashboard = useQuery({ queryKey: dashboardQueryKey(me?.id),
    queryFn: getDashboard, enabled: Boolean(me), staleTime: 30_000 });
  if (!me) return null;
  const available = navigationFor(me).filter((item) => item.available && item.key !== "home");
  const selected = dashboard.data?.selectedKeys.map((key) =>
    dashboard.data.availableMetrics.find((metric) => metric.key === key)).filter(
      (metric) => metric !== undefined) ?? [];
  return <>
    <section className="dashboard-summary" aria-labelledby="page-title">
      <div className="section-heading"><div><p className="eyebrow">حسب صلاحيات حسابك</p>
        <h1 id="page-title">بيانات العمل</h1></div>
          <Link to="/account" className="text-link dashboard-summary__preferences-link">اختيار المؤشرات</Link></div>
      {dashboard.isPending && <p role="status">جارٍ تحميل المؤشرات…</p>}
      {dashboard.isError && <div role="alert">تعذر تحميل المؤشرات.
        <button type="button" onClick={() => void dashboard.refetch()}>إعادة المحاولة</button></div>}
      {dashboard.data && (selected.length ? <div className="dashboard-metrics">
        {selected.map((metric) => <article className="dashboard-metric" key={metric.key}>
          <h2>{metric.label}</h2>
          <p className="dashboard-metric__value" dir="ltr">{metric.unit === "SAR"
            ? `${formatMoney(metric.value)} ${sarSymbol}` : metric.value}</p>
          <p className="dashboard-metric__scope">{metric.scope === "OWN"
            ? "بياناتك فقط" : "كل البيانات المسموح بها"}</p>
          <p className="dashboard-metric__description">{metric.description}</p>
        </article>)}
      </div> : <p>لا توجد بيانات طلبات أو مهام متاحة لحسابك حالياً.</p>)}
    </section>
    <section className="status-section" aria-labelledby="available-title"><div className="section-heading">
      <div><p className="eyebrow">حسب صلاحيات حسابك</p>
        <h2 id="available-title">الأقسام المتاحة</h2></div>
    </div><div className="status-grid">
      {available.length ? available.map((item) => <Link
        className="status-card status-card--link" key={item.key}
        to={item.to ?? "/"} aria-label={`فتح قسم ${item.label}`}>
        <span className="status-card__eyebrow">قسم متاح</span>
        <h3>{item.label}</h3><p>{["users", "roles", "catalog", "company"].includes(item.key)
          ? "يمكن فتح هذا القسم باستخدام حسابك الحالي."
          : "افتح القسم لعرض البيانات المسموح بها لحسابك."}</p>
        <span className="status-card__action" aria-hidden="true">فتح القسم <span className="status-card__arrow">←</span></span>
      </Link>) : <article className="status-card"><h3>لا توجد قوائم عمل مفعلة بعد</h3>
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
