import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { ApiError } from "../../../shared/api/client";
import { uncertainMutationFailure } from "../../../shared/api/commands";
import { useConnectionState } from "../../../shared/api/connection";
import { ConflictNotice } from "../../../shared/components/ConflictNotice";
import { ConnectionBanner } from "../../../shared/components/ConnectionBanner";
import { normalizeDigits } from "../../../shared/format/digits";
import { TextAreaField, TextField } from "../../../shared/forms/Fields";
import { getCompanySettings, updateCompanySettings, type CompanySettings,
  type CompanySettingsInput } from "../../company/companyApi";

function inputFrom(settings: CompanySettings): CompanySettingsInput {
  return { legalName: settings.legalName,
    commercialRegistration: settings.commercialRegistration,
    vatRegistration: settings.vatRegistration, address: settings.address,
    phone: settings.phone, email: settings.email, website: settings.website };
}

export function CompanySettingsEditor({ settings }: { settings: CompanySettings }) {
  const queryClient = useQueryClient();
  const writable = useConnectionState() === "online";
  const [base, setBase] = useState(settings);
  const [draft, setDraft] = useState<CompanySettingsInput>(inputFrom(settings));
  const [busy, setBusy] = useState(false);
  const [needsReview, setNeedsReview] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState("");
  const [confirmedAddress, setConfirmedAddress] = useState(false);
  const dirty = JSON.stringify(draft) !== JSON.stringify(inputFrom(base));
  const fields = error instanceof ApiError ? error.detail.fieldErrors : {};
  const addressChanged = draft.address !== base.address;
  const requiredValid = draft.legalName.trim() && draft.address.trim()
    && /^[0-9]{1,30}$/.test(draft.commercialRegistration)
    && /^[0-9]{1,30}$/.test(draft.vatRegistration);

  useEffect(() => {
    if (settings.version <= base.version) return;
    if (dirty) setNeedsReview(true);
    else { setBase(settings); setDraft(inputFrom(settings)); setNeedsReview(false); }
  }, [settings, base.version, dirty]);

  function change<K extends keyof CompanySettingsInput>(key: K,
    value: CompanySettingsInput[K]) {
    setDraft((old) => ({ ...old, [key]: value }));
    setError(null); setNotice("");
    if (key === "address") setConfirmedAddress(false);
  }

  async function save() {
    if (!dirty || !requiredValid || needsReview || busy || !writable
        || addressChanged && !confirmedAddress) return;
    setBusy(true); setError(null); setNotice("");
    try {
      const saved = await updateCompanySettings(draft, base.version);
      setBase(saved); setDraft(inputFrom(saved)); setConfirmedAddress(false);
      setNotice("حُفظت إعدادات الشركة. يسري التغيير على المستندات التي ستصدر لاحقاً فقط.");
      await queryClient.invalidateQueries({ queryKey: ["company-settings"] });
    } catch (failure) {
      setNeedsReview(uncertainMutationFailure(failure)
        || failure instanceof ApiError && failure.status === 409);
      setError(failure);
    } finally { setBusy(false); }
  }

  async function reviewCurrent() {
    setBusy(true); setError(null);
    try {
      const latest = await getCompanySettings();
      setBase(latest); setNeedsReview(false); setConfirmedAddress(false);
      setNotice("حُمّلت النسخة الحالية. بقيت مسودتك هنا؛ راجع الفروق قبل الحفظ.");
      await queryClient.invalidateQueries({ queryKey: ["company-settings"] });
    } catch (failure) { setError(failure); }
    finally { setBusy(false); }
  }

  return <section className="company-details company-details--editor" aria-labelledby="company-editor-title">
    <h2 id="company-editor-title">تعديل بيانات الشركة</h2>
    <p className="company-hint">تؤثر التعديلات في الفواتير والإيصالات التي ستُصدر لاحقاً فقط.
      المستندات الصادرة سابقاً لا تتغير.</p>
    <form noValidate className="company-form" onSubmit={(event) => {
      event.preventDefault(); void save();
    }}>
      <ConnectionBanner />
      <TextField className="company-form__wide" label="الاسم القانوني" value={draft.legalName} maxLength={200}
        error={fields.legalName} onChange={(value) => change("legalName", value)} disabled={busy} />
      <TextField label="رقم السجل التجاري" value={draft.commercialRegistration}
        maxLength={30} direction="ltr" error={fields.commercialRegistration}
        onChange={(value) => change("commercialRegistration", normalizeDigits(value))}
        disabled={busy} />
      <TextField label="رقم التسجيل الضريبي" value={draft.vatRegistration}
        maxLength={30} direction="ltr" error={fields.vatRegistration}
        onChange={(value) => change("vatRegistration", normalizeDigits(value))} disabled={busy} />
      <TextAreaField className="company-form__wide" label="العنوان" value={draft.address} maxLength={500} rows={3}
        error={fields.address} onChange={(value) => change("address", value)} disabled={busy} />
      {addressChanged && <label className="company-address-confirm company-form__wide">
        <input type="checkbox" checked={confirmedAddress} disabled={busy}
          onChange={(event) => setConfirmedAddress(event.target.checked)} />
        أؤكد اعتماد تعديل العنوان للمستندات التي ستُصدر لاحقاً
      </label>}
      <TextField label="هاتف الشركة" optional value={draft.phone ?? ""} maxLength={50}
        direction="ltr" error={fields.phone}
        onChange={(value) => change("phone", normalizeDigits(value) || null)}
        disabled={busy} />
      <TextField label="بريد الشركة الإلكتروني" optional value={draft.email ?? ""}
        maxLength={254} direction="ltr" error={fields.email}
        onChange={(value) => change("email", value || null)} disabled={busy} />
      <TextField className="company-form__wide" label="موقع الشركة" optional value={draft.website ?? ""} maxLength={255}
        direction="ltr" error={fields.website}
        onChange={(value) => change("website", value || null)} disabled={busy} />
      {needsReview && <ConflictNotice
        message="قد تكون البيانات تغيرت أو حُفظت رغم فقد الرد. حمّل النسخة الحالية وراجع مسودتك قبل إعادة الإرسال."
        onRefresh={() => { void reviewCurrent(); }} />}
      {Boolean(error) && !needsReview && <p className="company-error" role="alert">
        {error instanceof Error ? error.message : "تعذر حفظ إعدادات الشركة."}</p>}
      {notice && <p className="company-notice" role="status">{notice}</p>}
      <button className="company-button" disabled={!dirty || !requiredValid || !writable
        || busy || needsReview || addressChanged && !confirmedAddress}>
        {busy ? "جارٍ الحفظ…" : "حفظ بيانات الشركة"}</button>
    </form>
  </section>;
}
