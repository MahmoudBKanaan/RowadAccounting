import { useMemo } from "react";
import type { CatalogItem } from "../catalog/catalogApi";
import { DecimalField, SelectField, TextField } from "../../shared/forms/Fields";
import { OrderCatalogSelect } from "./OrderCatalogSelect";
import { groupCatalogByUsage } from "./catalogUsage";

export type EditableLine = {
  key: string; savedLineId?: string; catalogItemId: string; catalogVersion?: number;
  categoryId?: string; categoryNameAr?: string;
  nameAr?: string; unit?: string; catalogUnitGross?: string; quantity: string;
  itemCount: string; lengthCm: string; widthCm: string;
  selectedOptionIds: string[];
  linePricing: "NONE" | "DISCOUNT_5" | "DISCOUNT_10" | "MANUAL";
  note: string; manualPrice: string;
};

type Props = {
  lines: EditableLine[]; catalog: CatalogItem[]; disabled: boolean;
  fieldErrors: Record<string, string>;
  onChange: (key: string, patch: Partial<EditableLine>) => void;
  onAdd: () => void; onRemove: (key: string) => void;
};

export function OrderLinesEditor({ lines, catalog,
  disabled, fieldErrors, onChange, onAdd, onRemove }: Props) {
  const { categories, itemsByCategory, itemsById } = useMemo(
    () => groupCatalogByUsage(catalog), [catalog]);

  return <fieldset className="order-lines" disabled={disabled} aria-labelledby="order-lines-title">
    <h2 id="order-lines-title" className="order-editor__section-title">بنود الطلب</h2>
    {lines.map((line, index) => {
      const selected = itemsById.get(line.catalogItemId);
      const categoryId = selected?.categoryId ?? line.categoryId ?? "";
      const categoryItems = itemsByCategory.get(categoryId) ?? [];
      const unit = line.unit ?? selected?.unit;
      const needsLength = unit === "المتر الطولي" || unit === "المتر المربع";
      const needsWidth = unit === "المتر المربع";
      const savedCategoryValue = categoryId || line.categoryNameAr || "saved-category";
      const categoryValue = line.savedLineId ? savedCategoryValue : categoryId;
      const categoryOptions = line.savedLineId
        ? [{ value: savedCategoryValue, label: line.categoryNameAr
          ?? selected?.categoryNameAr ?? "الفئة المحفوظة" }] : categories;
      const itemOptions = line.savedLineId
        ? [{ value: line.catalogItemId, label: line.nameAr ?? selected?.nameAr ?? "الصنف المحفوظ" }]
        : categoryItems.map((item) => ({ value: item.id, label: item.nameAr }));
      return <div className="order-lines__item" key={line.key} dir="rtl">
        <div className="order-lines__heading"><h3>البند {index + 1}</h3>
          {lines.length > 1 && <button type="button" onClick={() => onRemove(line.key)}>
            إزالة البند</button>}</div>

        <div className="order-lines__row order-lines__row--identity">
          <OrderCatalogSelect label="فئة البند" placeholder="الفئة"
            value={categoryValue} options={categoryOptions}
            disabled={Boolean(line.savedLineId) || categories.length === 0}
            onChange={(id) => {
              if (id === categoryId) return;
              onChange(line.key, { categoryId: id, catalogItemId: "", catalogVersion: undefined,
                nameAr: undefined, unit: undefined, catalogUnitGross: undefined,
                selectedOptionIds: [], lengthCm: "", widthCm: "",
                itemCount: "1", linePricing: "NONE", manualPrice: "" });
            }} />
          <OrderCatalogSelect label="المنتج أو الخدمة" placeholder={categoryId
            ? "اسم الصنف" : "اختر الفئة أولاً"}
            value={line.catalogItemId} disabled={Boolean(line.savedLineId) || !categoryId}
            error={fieldErrors[`items[${index}].catalogItemId`]}
            options={itemOptions}
            onChange={(id) => {
              const item = itemsById.get(id);
              onChange(line.key, { categoryId, catalogItemId: id, catalogVersion: item?.version,
                nameAr: item?.nameAr, unit: item?.unit,
                catalogUnitGross: item?.grossPrice ?? undefined,
                selectedOptionIds: [], lengthCm: "", widthCm: "",
                itemCount: "1", linePricing: "NONE", manualPrice: "" });
            }} />
          <DecimalField label="الطول بالسنتيمتر (cm)" placeholder="الطول (سم)"
            value={needsLength ? line.lengthCm : ""} scale={3} optional={!needsLength}
            disabled={!needsLength}
            onChange={(value) => onChange(line.key, { lengthCm: value })} />
          <DecimalField label="العرض بالسنتيمتر (cm)" placeholder="العرض (سم)"
            value={needsWidth ? line.widthCm : ""} scale={3} optional={!needsWidth}
            disabled={!needsWidth}
            onChange={(value) => onChange(line.key, { widthCm: value })} />
        </div>

        <div className="order-lines__row order-lines__row--configuration">
          <TextField label={needsLength ? "عدد النسخ/المنتجات" : "عدد الوحدات"}
            placeholder="العدد" value={line.itemCount} maxLength={6}
            error={!/^\d+$/.test(line.itemCount) || Number(line.itemCount) < 1
              ? "أدخل عدداً صحيحاً موجباً." : undefined}
            onChange={(value) => onChange(line.key, { itemCount: value })} />
          <div className="order-lines__pricing-cell">
            <SelectField label={`تسعير البند ${index + 1}`} placeholder="طريقة التسعير"
              value={line.linePricing === "MANUAL" ? "MANUAL" : "CATALOG"}
              options={[{ value: "CATALOG", label: "التسعير: سعر الكتالوج" },
                { value: "MANUAL", label: "التسعير: سعر يدوي" }]}
              onChange={(value) => onChange(line.key, {
                linePricing: value === "MANUAL" ? "MANUAL" : "NONE",
                manualPrice: value === "MANUAL" ? line.manualPrice : "",
              })} />
            {line.linePricing === "MANUAL" && <DecimalField
              label={`السعر اليدوي الشامل للضريبة لكل ${unit ?? "وحدة"} (ر.س)`}
              placeholder="السعر اليدوي (ر.س)" value={line.manualPrice} scale={2}
              error={fieldErrors[`items[${index}].configuration.manualUnitGross`]}
              onChange={(value) => onChange(line.key, { manualPrice: value })} />}
          </div>
          <SelectField label={`خصم البند ${index + 1}`} placeholder="الخصم"
            value={line.linePricing === "MANUAL" ? "NONE" : line.linePricing}
            disabled={line.linePricing === "MANUAL"}
            options={[{ value: "NONE", label: "الخصم: بدون خصم" },
              { value: "DISCOUNT_5", label: "الخصم: ٥٪" },
              { value: "DISCOUNT_10", label: "الخصم: ١٠٪" }]}
            onChange={(value) => onChange(line.key, {
              linePricing: value as EditableLine["linePricing"],
            })} />
          <TextField label="تفاصيل هذا البند" placeholder="تفاصيل إضافية (اختياري)"
            optional value={line.note} maxLength={500}
            error={fieldErrors[`items[${index}].note`]}
            onChange={(value) => onChange(line.key, { note: value })} />
        </div>

        <div className="order-lines__row order-lines__row--options"
          role="group" aria-label="المواصفات المتاحة">
          {selected?.options.length ? selected.options.map((option) =>
            <button key={option.id} type="button" className="order-lines__option"
              aria-pressed={line.selectedOptionIds.includes(option.id)}
              onClick={() => {
                let next = line.selectedOptionIds.filter((id) => id !== option.id);
                if (!line.selectedOptionIds.includes(option.id)) {
                  if (option.groupKey) next = next.filter((id) =>
                    selected.options.find((entry) => entry.id === id)?.groupKey !== option.groupKey);
                  next.push(option.id);
                }
                onChange(line.key, { selectedOptionIds: next });
              }}>{option.labelAr}</button>)
            : <span className="order-lines__options-placeholder">المواصفات المتاحة</span>}
        </div>
      </div>;
    })}
    <button type="button" onClick={onAdd} disabled={lines.length >= 100}>إضافة بند</button>
    {lines.length >= 100 && <p>الحد الأقصى مئة بند.</p>}
  </fieldset>;
}
