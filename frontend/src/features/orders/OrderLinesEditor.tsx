import type { CatalogItem } from "../catalog/catalogApi";
import { DecimalField, SelectField, TextField } from "../../shared/forms/Fields";
import { SarAmount } from "../../shared/format/identifiers";
import { validateDecimalText } from "../../shared/format/money";

export type EditableLine = {
  key: string;
  savedLineId?: string;
  catalogItemId: string;
  catalogVersion?: number;
  nameAr?: string;
  unit?: string;
  catalogUnitGross?: string;
  quantity: string;
  note: string;
  manualPrice: string;
};

type Props = {
  lines: EditableLine[];
  catalog: CatalogItem[];
  catalogSearch: string;
  onCatalogSearch: (value: string) => void;
  mode: "CATALOG" | "MANUAL";
  disabled: boolean;
  fieldErrors: Record<string, string>;
  onChange: (key: string, patch: Partial<EditableLine>) => void;
  onAdd: () => void;
  onRemove: (key: string) => void;
};

export function OrderLinesEditor({ lines, catalog, catalogSearch, onCatalogSearch,
  mode, disabled, fieldErrors, onChange, onAdd, onRemove }: Props) {
  return <fieldset className="order-lines" disabled={disabled}>
    <legend>بنود الطلب</legend>
    <TextField label="ابحث عن منتج أو خدمة" optional value={catalogSearch}
      onChange={onCatalogSearch} placeholder="ابحث بالاسم في الكتالوج النشط" />
    {lines.map((line, index) => {
      const selected = catalog.find((item) => item.id === line.catalogItemId);
      const reference = line.savedLineId ? line.catalogUnitGross : selected?.grossPrice;
      return <div className="order-lines__item" key={line.key}>
        <div className="order-lines__heading"><h3>البند {index + 1}</h3>
          {lines.length > 1 && <button type="button" onClick={() => onRemove(line.key)}>
            إزالة البند</button>}</div>
        {line.savedLineId ? <p>الصنف المحفوظ: {line.nameAr} — {line.unit}. تبقى بياناته التاريخية كما هي.</p>
          : <SelectField label="المنتج أو الخدمة" value={line.catalogItemId}
            error={fieldErrors[`items[${index}].catalogItemId`]}
            options={catalog.map((item) => ({ value: item.id,
              label: `${item.nameAr} — ${item.unit}` }))}
            onChange={(id) => {
              const item = catalog.find((entry) => entry.id === id);
              onChange(line.key, { catalogItemId: id, catalogVersion: item?.version,
                nameAr: item?.nameAr, unit: item?.unit,
                catalogUnitGross: item?.grossPrice ?? undefined, manualPrice: "" });
            }} />}
        {reference && <p className="order-lines__reference">سعر الكتالوج المرجعي: <SarAmount value={reference} />
          {line.savedLineId && " (محفوظ وقت إنشاء الطلب)"}</p>}
        {!line.savedLineId && selected && line.catalogVersion !== selected.version &&
          <button type="button" onClick={() => onChange(line.key, {
            catalogVersion: selected.version, catalogUnitGross: selected.grossPrice ?? undefined,
          })}>استخدام نسخة الكتالوج الحالية</button>}
        <div className="order-lines__fields">
          <DecimalField label="الكمية" value={line.quantity} scale={3}
            error={fieldErrors[`items[${index}].quantity`] ?? validateDecimalText(line.quantity, 3)}
            onChange={(value) => onChange(line.key, { quantity: value })} />
          {mode === "MANUAL" && <DecimalField label="سعر الوحدة اليدوي الشامل للضريبة (ر.س)"
            value={line.manualPrice} scale={2}
            error={fieldErrors[`items[${index}].unitPriceGross`] ?? validateDecimalText(line.manualPrice, 2)}
            onChange={(value) => onChange(line.key, { manualPrice: value })} />}
          <TextField label="ملاحظة البند" optional value={line.note} maxLength={500}
            error={fieldErrors[`items[${index}].note`]}
            onChange={(value) => onChange(line.key, { note: value })} />
        </div>
      </div>;
    })}
    <button type="button" onClick={onAdd} disabled={lines.length >= 100}>إضافة بند</button>
    {lines.length >= 100 && <p>الحد الأقصى مئة بند.</p>}
  </fieldset>;
}
