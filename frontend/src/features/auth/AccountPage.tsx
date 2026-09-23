import { useState, type FormEvent } from "react";
import { useNavigate } from "react-router";
import { ApiError } from "../../shared/api/client";
import { useSession } from "../../app/SessionProvider";
import { BrandLogo } from "../../shared/assets/BrandLogo";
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
    if (Array.from(replacement).length < 12 || Array.from(replacement).length > 128) {
      setError("كلمة المرور الجديدة يجب أن تتكون من ١٢ إلى ١٢٨ حرفاً.");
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
      minLength={12} maxLength={128} value={replacement} required
      onChange={(event) => setReplacement(event.target.value)} /></label>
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
  return <section className="auth-card" aria-labelledby="account-title">
    <p className="eyebrow">حسابي</p><h1 id="account-title">إعدادات الحساب</h1>
    <dl className="auth-identity"><div><dt>اسم العرض</dt><dd>{me?.displayName}</dd></div>
      <div><dt>اسم المستخدم</dt><dd dir="ltr">{me?.username}</dd></div></dl>
    <h2>تغيير كلمة المرور</h2>
    <p>سيتم إنهاء هذه الجلسة بعد التغيير لحماية حسابك.</p>
    <PasswordForm forced={false} />
  </section>;
}
