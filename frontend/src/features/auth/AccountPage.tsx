import { useEffect, useState, type FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { ApiError } from "../../shared/api/client";
import { useSession } from "../../app/SessionProvider";
import { BrandLogo } from "../../shared/assets/BrandLogo";
import { SoundActivation } from "../../shared/notifications/SoundActivation";
import { dashboardQueryKey, getDashboard, saveDashboardSelection } from "../dashboard/dashboardApi";
import { validNewPassword } from "./passwordPolicy";
import "./auth.css";

function PasswordForm({ forced }: { forced: boolean }) {
  const { changePassword } = useSession();
  const navigate = useNavigate();
  const [current, setCurrent] = useState("");
  const [replacement, setReplacement] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(event: FormEvent) {
    event.preventDefault(); setError("");
    if (!current) { setError("كلمة المرور الحالية مطلوبة."); return; }
    if (!validNewPassword(replacement)) {
      setError("كلمة المرور الجديدة يجب أن تتكون من ٨ إلى ١٢٨ حرفاً وتحتوي حرفاً صغيراً وحرفاً كبيراً ورقماً. الرموز اختيارية.");
      return;
    }
    setBusy(true);
    try {
      await changePassword(current, replacement);
      setCurrent(""); setReplacement("");
      navigate("/login", { replace: true,
        state: { changed: true, ...(forced ? {} : { from: "/account" }) } });
    } catch (failure) {
      setCurrent(""); setReplacement("");
      setError(failure instanceof ApiError && failure.status === 401
        ? "انتهت الجلسة. سجّل الدخول مجدداً."
        : failure instanceof ApiError ? failure.message
          : "تعذر تغيير كلمة المرور. حاول مرة أخرى.");
    } finally { setBusy(false); }
  }

  return <form className="auth-form" noValidate onSubmit={submit}>
    <label>كلمة المرور الحالية<input type="password" autoComplete="current-password"
      value={current} required onChange={(event) => setCurrent(event.target.value)} /></label>
    <label>كلمة المرور الجديدة<input type="password" autoComplete="new-password"
      minLength={8} maxLength={128} value={replacement} required
      onChange={(event) => setReplacement(event.target.value)} /></label>
    <small>٨ أحرف على الأقل، بينها حرف صغير وحرف كبير ورقم. الرموز اختيارية.</small>
    {error && <p className="auth-error" role="alert">{error}</p>}
    <button disabled={busy}>{busy ? "جارٍ الحفظ…" : forced
      ? "تغيير كلمة المرور ومتابعة الدخول" : "تغيير كلمة المرور"}</button>
  </form>;
}

export function ForcedChangePage() {
  return <section className="auth-card" aria-labelledby="forced-title">
    <BrandLogo className="auth-card__logo" />
    <h1 id="forced-title">تغيير كلمة المرور المؤقتة</h1>
    <p>يجب تغييرها قبل فتح بيانات العمل. بعد الحفظ، سجّل الدخول بالكلمة الجديدة.</p>
    <PasswordForm forced />
  </section>;
}

export function AccountPage() {
  const { me } = useSession();
  return <article className="auth-card account-settings" aria-labelledby="account-title">
    <header className="account-settings__header">
      <p className="eyebrow">حسابي</p><h1 id="account-title">إعدادات الحساب</h1>
    </header>
    <section className="account-settings__profile" aria-label="بيانات الحساب والأمان">
      <div className="account-settings__profile-grid">
        <div>
          <h2>بيانات الحساب</h2>
          <dl className="auth-identity"><div><dt>اسم العرض</dt><dd>{me?.displayName}</dd></div>
            <div><dt>اسم المستخدم</dt><dd dir="ltr">{me?.username}</dd></div></dl>
        </div>
        <div>
          <h2>تغيير كلمة المرور</h2>
          <p>سيتم إنهاء هذه الجلسة بعد التغيير لحماية حسابك.</p>
          <PasswordForm forced={false} />
        </div>
      </div>
      {me && <SoundActivation me={me} />}
    </section>
    {me && <DashboardPreferences userId={me.id} />}
  </article>;
}

function DashboardPreferences({ userId }: { userId: string }) {
  const queryClient = useQueryClient();
  const queryKey = dashboardQueryKey(userId);
  const dashboard = useQuery({ queryKey, queryFn: getDashboard, staleTime: 30_000 });
  const [selected, setSelected] = useState<string[]>([]);
  const [saving, setSaving] = useState(false);
  const [message, setMessage] = useState("");
  useEffect(() => {
    if (dashboard.data) setSelected(dashboard.data.selectedKeys);
  }, [dashboard.data]);
  const required = Math.min(6, dashboard.data?.availableMetrics.length ?? 0);
  const changed = selected.join("|") !== dashboard.data?.selectedKeys.join("|");

  async function save() {
    if (!dashboard.data || selected.length !== required) return;
    setSaving(true); setMessage("");
    try {
      const saved = await saveDashboardSelection(selected, dashboard.data.preferencesVersion);
      queryClient.setQueryData(queryKey, saved);
      setMessage("حُفظت مؤشرات الصفحة الرئيسية.");
    } catch (failure) {
      setMessage(failure instanceof ApiError ? failure.message : "تعذر حفظ المؤشرات. حاول مرة أخرى.");
      await dashboard.refetch();
    } finally { setSaving(false); }
  }

  return <section className="dashboard-preferences" aria-labelledby="dashboard-preferences-title">
    <p className="eyebrow">الصفحة الرئيسية</p>
    <h2 id="dashboard-preferences-title">اختر مؤشراتك</h2>
    <p>اختر {required} مؤشرات لعرضها في الصفحة الرئيسية. تظهر المؤشرات التي تسمح بها صلاحياتك الحالية فقط.</p>
    {dashboard.isPending && <p role="status">جارٍ تحميل المؤشرات…</p>}
    {dashboard.isError && <p role="alert">تعذر تحميل المؤشرات.
      <button type="button" onClick={() => void dashboard.refetch()}>إعادة المحاولة</button></p>}
    {dashboard.data && (required ? <>
      <p className="dashboard-preferences__count" aria-live="polite">المحدد: {selected.length} من {required}</p>
      <div className="dashboard-preferences__grid">{dashboard.data.availableMetrics.map((metric) =>
        <label className="dashboard-preferences__choice" key={metric.key}>
          <input type="checkbox" checked={selected.includes(metric.key)}
            disabled={saving || (!selected.includes(metric.key) && selected.length >= required)}
            onChange={(event) => setSelected((current) => event.target.checked
              ? [...current, metric.key] : current.filter((key) => key !== metric.key))} />
          <span><strong>{metric.label}</strong><small>{metric.description}</small></span>
        </label>)}</div>
      <button className="dashboard-preferences__save" type="button" disabled={saving || !changed || selected.length !== required}
        onClick={() => void save()}>{saving ? "جارٍ الحفظ…" : "حفظ المؤشرات"}</button>
    </> : <p>لا تتوفر مؤشرات لحسابك حالياً.</p>)}
    {message && <p role="status">{message}</p>}
  </section>;
}
