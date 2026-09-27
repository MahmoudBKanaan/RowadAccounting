import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { ApiError } from "../../shared/api/client";
import { uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { ConflictNotice } from "../../shared/components/ConflictNotice";
import { trackProtectedDownloadUrl } from "../../app/session";
import { getActiveLogo, uploadApprovedLogo, type CompanySettings,
  type LogoVariant } from "./companyApi";

export function CompanyLogoEditor({ settings }: { settings: CompanySettings }) {
  const queryClient = useQueryClient();
  const writable = useConnectionState() === "online";
  const [variant, setVariant] = useState<LogoVariant>("FULL_COLOR");
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<string | null>(null);
  const [previewError, setPreviewError] = useState("");
  const [error, setError] = useState("");
  const [needsRefresh, setNeedsRefresh] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");

  useEffect(() => {
    if (!settings.logoAssetId) { setPreview(null); return; }
    const controller = new AbortController();
    let localUrl: string | null = null;
    let untrack: (() => void) | null = null;
    setPreview(null); setPreviewError("");
    void getActiveLogo(settings.logoAssetId, controller.signal).then((blob) => {
      if (controller.signal.aborted) return;
      localUrl = URL.createObjectURL(blob);
      untrack = trackProtectedDownloadUrl(localUrl);
      setPreview(localUrl);
    }).catch((failure: unknown) => {
      if (!controller.signal.aborted) setPreviewError(failure instanceof Error
        ? failure.message : "تعذر عرض الشعار النشط.");
    });
    return () => {
      controller.abort();
      if (localUrl) URL.revokeObjectURL(localUrl);
      untrack?.();
    };
  }, [settings.logoAssetId]);

  async function upload() {
    if (!file || needsRefresh) return;
    setError(""); setNotice(""); setBusy(true);
    try {
      const result = await uploadApprovedLogo(file, variant, settings.version);
      setFile(null);
      setNotice(`اعتُمدت نسخة الشعار رقم ${result.version} ونُشّطت.`);
      await queryClient.invalidateQueries({ queryKey: ["company-settings"] });
    } catch (failure) {
      const uncertain = uncertainMutationFailure(failure);
      const stale = failure instanceof ApiError && failure.status === 409;
      setNeedsRefresh(uncertain || stale);
      setError(uncertain
        ? "قد تكون الصورة حُفظت رغم فقد الرد. حدّث الإعدادات قبل أي إعادة إرسال."
        : failure instanceof Error ? failure.message : "تعذر رفع الشعار.");
    } finally { setBusy(false); }
  }

  async function refresh() {
    setNeedsRefresh(false); setError(""); setFile(null);
    await queryClient.invalidateQueries({ queryKey: ["company-settings"] });
  }

  return <section className="company-logo" aria-labelledby="company-logo-title">
    <h2 id="company-logo-title">الشعار النشط</h2>
    {settings.logoAssetId ? <div className="company-logo__frame">
      {preview ? <img src={preview} alt="الشعار النشط المعتمد للشركة" />
        : <p role="status">جارٍ تحميل الشعار…</p>}
    </div> : <div className="company-logo__empty">
      <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
        <path d="M4 3h16a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm0 2v14h16V5H4Zm3 11 3-4 2 2 3-4 3 6H7Zm1-8a1.5 1.5 0 1 1 0 3 1.5 1.5 0 0 1 0-3Z" />
      </svg>
      <p>لم يُعتمد شعار جديد في النظام بعد.</p>
    </div>}
    {previewError && <p className="company-error" role="alert">{previewError}</p>}
    {settings.logoAssetId && <p>نسخة الشعار النشط: {settings.logoVersion}</p>}
    <p className="company-hint">عرض الشعار الكامل لا يقل عن ١٢٠ بكسل على الشاشة.
      تُراجع مساحة الأمان الدقيقة مقابل دليل الشعار عند استلام الأصل المعتمد.</p>
    <div className="company-logo__form">
      <label>الصيغة المعتمدة
        <select value={variant} onChange={(event) => setVariant(event.target.value as LogoVariant)}>
          <option value="FULL_COLOR">الشعار الكامل الملون</option>
          <option value="MONOCHROME">النسخة أحادية اللون</option>
          <option value="MONOGRAM">الرمز</option>
        </select></label>
      <label>ملف PNG المعتمد فقط
        <input type="file" accept="image/png,.png" onChange={(event) => {
          setFile(event.target.files?.[0] ?? null); setError(""); setNotice("");
        }} /></label>
      <p className="company-hint">يلزم اعتماد بصمة الملف في إعدادات المضيف أولاً.
        لا تُقبل ملفات SVG أو HTML أو الملفات التنفيذية.</p>
      {file && <p>الملف المحدد: {file.name}</p>}
      {notice && <p className="company-notice" role="status">{notice}</p>}
      {error && (needsRefresh ? <ConflictNotice message={error} onRefresh={() => {
        void refresh(); }} /> : <p className="company-error" role="alert">{error}</p>)}
      <button type="button" className="company-button" disabled={!file || !writable || busy
        || needsRefresh || Boolean(file && file.size > 2_000_000)} onClick={() => { void upload(); }}>
        {busy ? "جارٍ رفع الشعار…" : "اعتماد الشعار وتنشيطه"}</button>
      {file && file.size > 2_000_000 && <p className="company-error" role="alert">
        حجم الشعار يتجاوز ٢ ميغابايت.</p>}
    </div>
  </section>;
}
