import { useState } from "react";
import { ApiError } from "../../shared/api/client";
import { ConflictNotice } from "../../shared/components/ConflictNotice";
import { ConnectionBanner } from "../../shared/components/ConnectionBanner";
import { validateDecimalText } from "../../shared/format/money";
import { ManagedDialog } from "../../shared/forms/ManagedDialog";
import { DecimalField, SelectField, TextField } from "../../shared/forms/Fields";
import type { CatalogCategory, CatalogInput, CatalogItem } from "./catalogApi";

export type CatalogDraft = CatalogInput & { original: CatalogItem | null };

export function draftFromItem(item: CatalogItem | null): CatalogDraft {
  return item ? { original: item, nameAr: item.nameAr, categoryId: item.categoryId,
    kind: item.kind, unit: item.unit, grossPrice: item.grossPrice, active: item.active }
    : { original: null, nameAr: "", categoryId: "", kind: "PRODUCT", unit: "",
      grossPrice: null, active: false };
}

export function CatalogEditor({ draft, categories, busy, writable, error, needsRefresh, onChange, onClose,
  onSave, onRefresh }: { draft: CatalogDraft; categories: CatalogCategory[]; busy: boolean;
  writable: boolean; error: unknown; needsRefresh: boolean; onChange: (next: CatalogDraft) => void;
  onClose: () => void; onSave: () => void; onRefresh: () => void }) {
  const [submitted, setSubmitted] = useState(false);
  const stale = needsRefresh || error instanceof ApiError && error.status === 409;
  const fields = error instanceof ApiError ? error.detail.fieldErrors : {};
  const price = draft.grossPrice ?? "";
  const priceError = validateDecimalText(price, 2, draft.active, true);
  const valid = Boolean(draft.nameAr.trim() && draft.categoryId && draft.unit.trim()
    && !priceError && (!draft.active || price));
  return <ManagedDialog titleId="catalog-editor-title" onEscape={onClose} busy={busy}
    className="catalog-dialog">
    <div className="catalog-dialog__heading"><h2 id="catalog-editor-title">
      {draft.original ? "تعديل المنتج أو الخدمة" : "إضافة منتج أو خدمة"}</h2>
      <button type="button" className="catalog-text-button" onClick={onClose}>إغلاق</button></div>
    <form noValidate className="catalog-form" onSubmit={(event) => {
      event.preventDefault(); setSubmitted(true); if (valid) onSave();
    }}>
      <ConnectionBanner />
      <TextField label="الاسم بالعربية" value={draft.nameAr} maxLength={200}
        error={fields.nameAr ?? (submitted && !draft.nameAr.trim() ? "الاسم مطلوب" : null)}
        onChange={(nameAr) => onChange({ ...draft, nameAr })} />
      <SelectField label="الفئة" value={draft.categoryId}
        options={categories.map((category) => ({ value: category.id, label: category.nameAr }))}
        error={fields.categoryId ?? (submitted && !draft.categoryId ? "اختر فئة" : null)}
        onChange={(categoryId) => onChange({ ...draft, categoryId })} />
      <SelectField label="التصنيف" value={draft.kind} options={[
        { value: "PRODUCT", label: "منتج" }, { value: "SERVICE", label: "خدمة" },
      ]} onChange={(kind) => onChange({ ...draft, kind: kind as CatalogInput["kind"] })} />
      <TextField label="الوحدة" value={draft.unit} maxLength={50}
        error={fields.unit ?? (submitted && !draft.unit.trim() ? "الوحدة مطلوبة" : null)}
        onChange={(unit) => onChange({ ...draft, unit })} />
      <DecimalField label="السعر الشامل لضريبة القيمة المضافة (ر.س)" optional={!draft.active}
        value={price} scale={2} error={fields.grossPrice ?? (submitted ? priceError : null)}
        onChange={(grossPrice) => onChange({ ...draft, grossPrice: grossPrice || null })} />
      <p className="catalog-hint">يمكن حفظ الصنف دون سعر وهو غير نشط. يلزم سعر أكبر من صفر لتفعيله.</p>
      <label className="catalog-toggle"><input type="checkbox" checked={draft.active}
        onChange={(event) => onChange({ ...draft, active: event.target.checked })} />
        نشط ومتاح للاختيار في الطلبات</label>
      {Boolean(error) && (stale
        ? <ConflictNotice message={error instanceof Error ? error.message
          : "حدّث القائمة قبل إعادة المحاولة."} onRefresh={onRefresh} />
        : <p className="catalog-error" role="alert">{error instanceof Error ? error.message
          : "تعذر حفظ الصنف."}</p>)}
      <div className="catalog-dialog__actions">
        <button type="button" className="catalog-button catalog-button--quiet" onClick={onClose}>إلغاء</button>
        <button className="catalog-button" disabled={busy || !writable || stale || !categories.length}>
          {busy ? "جارٍ الحفظ…" : "حفظ"}</button>
      </div>
    </form>
  </ManagedDialog>;
}
