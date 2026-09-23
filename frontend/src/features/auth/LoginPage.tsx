import { useState, type FormEvent } from "react";
import { useLocation, useNavigate } from "react-router";
import { ApiError } from "../../shared/api/client";
import { useSession } from "../../app/SessionProvider";
import { safeReturnPath } from "../../app/routePolicy";
import { BrandLogo } from "../../shared/assets/BrandLogo";
import "./auth.css";

export function LoginPage() {
  const { logIn } = useSession();
  const navigate = useNavigate();
  const location = useLocation();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(event: FormEvent) {
    event.preventDefault(); setError("");
    if (!username.trim() || !password) {
      setError("اسم المستخدم وكلمة المرور مطلوبان.");
      return;
    }
    setBusy(true);
    try {
      await logIn(username, password);
      setPassword("");
      const desired = (location.state as { from?: string } | null)?.from;
      navigate(safeReturnPath(desired), { replace: true });
    } catch (failure) {
      setPassword("");
      setError(failure instanceof ApiError && failure.status === 429
        ? "تكررت محاولات الدخول. انتظر قليلاً ثم حاول مرة أخرى."
        : failure instanceof ApiError && failure.status === 401
          ? "اسم المستخدم أو كلمة المرور غير صحيحين."
          : "تعذر تسجيل الدخول. تحقق من الاتصال بالنظام المحلي وحاول مرة أخرى.");
    } finally { setBusy(false); }
  }

  return <main className="login-screen" lang="ar" dir="rtl">
    <section className="auth-card" aria-labelledby="login-title">
    <BrandLogo className="auth-card__logo" />
    <p className="eyebrow">دخول محلي آمن</p>
    <h1 id="login-title">تسجيل الدخول</h1>
    <p>استخدم حسابك الشخصي. لا تُحفظ كلمة المرور في هذا المتصفح.</p>
    <form className="auth-form" noValidate onSubmit={submit}>
      <label>اسم المستخدم<input autoComplete="username" value={username} required
        onChange={(event) => setUsername(event.target.value)} /></label>
      <label>كلمة المرور<input type="password" autoComplete="current-password" value={password}
        required onChange={(event) => setPassword(event.target.value)} /></label>
      {error && <p className="auth-error" role="alert">{error}</p>}
      <button disabled={busy}>{busy ? "جارٍ الدخول…" : "تسجيل الدخول"}</button>
    </form>
    </section>
  </main>;
}
