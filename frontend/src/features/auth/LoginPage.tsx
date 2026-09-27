import { useState, type FormEvent } from "react";
import { useLocation, useNavigate } from "react-router";
import { ApiError } from "../../shared/api/client";
import { useSession } from "../../app/SessionProvider";
import { safeReturnPath } from "../../app/routePolicy";
import { BrandLogo } from "../../shared/assets/BrandLogo";
import "./auth.css";

const rememberedUsernameKey = "rowad:lastUsername";

function readRememberedUsername(): string {
  try { return window.localStorage.getItem(rememberedUsernameKey) ?? ""; }
  catch { return ""; }
}

function rememberUsername(username: string): void {
  try { window.localStorage.setItem(rememberedUsernameKey, username); }
  catch { /* Login still succeeds if local browser storage is unavailable. */ }
}

function offerBrowserPasswordSave(username: string, password: string): void {
  const PasswordCredential = (window as Window & {
    PasswordCredential?: new (data: { id: string; password: string }) => Credential;
  }).PasswordCredential;
  if (!PasswordCredential || !navigator.credentials?.store) return;
  try {
    void navigator.credentials.store(new PasswordCredential({ id: username, password }))
      .catch(() => { /* Browser settings may decline saving; login still succeeds. */ });
  } catch { /* Password saving is optional and must not interrupt login. */ }
}

export function LoginPage() {
  const { logIn } = useSession();
  const navigate = useNavigate();
  const location = useLocation();
  const [username, setUsername] = useState(readRememberedUsername);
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
      await logIn(username, password, (authenticatedUsername) => {
        rememberUsername(authenticatedUsername);
        offerBrowserPasswordSave(authenticatedUsername, password);
      });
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
    <p>استخدم حسابك الشخصي. يمكنك حفظ كلمة المرور في مدير كلمات المرور بالمتصفح.</p>
    <form className="auth-form" noValidate onSubmit={submit}>
      <label htmlFor="login-username">اسم المستخدم<input id="login-username" name="username"
        autoComplete="username" value={username} required
        onChange={(event) => setUsername(event.target.value)} /></label>
      <label htmlFor="login-password">كلمة المرور<input id="login-password" name="password"
        type="password" autoComplete="current-password" value={password} required
        onChange={(event) => setPassword(event.target.value)} /></label>
      {error && <p className="auth-error" role="alert">{error}</p>}
      <button type="submit" disabled={busy}>{busy ? "جارٍ الدخول…" : "تسجيل الدخول"}</button>
    </form>
    </section>
  </main>;
}
