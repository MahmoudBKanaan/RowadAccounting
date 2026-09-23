import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { listCatalogItems } from "../catalog/catalogApi";
import { validateDecimalText } from "../../shared/format/money";
import { DecimalField, SelectField } from "../../shared/forms/Fields";
import { PriceSummary } from "./PriceSummary";
import type { OrderPreviewInput } from "./previewApi";
import "./orders.css";

const asWireDecimal = (text: string, places: 2 | 3): string => {
  const [whole, fraction = ""] = text.trim().split(".");
  return `${whole}.${fraction.padEnd(places, "0")}`;
};

/** A preview-only slice; the full create command and multi-line editor are later work. */
export function OrderPreviewPage() {
  const catalog = useQuery({ queryKey: ["order-preview-catalog"],
    queryFn: ({ signal }) => listCatalogItems(0, 100, "", "active", signal), retry: false });
  const [itemId, setItemId] = useState("");
  const [quantity, setQuantity] = useState("1.000");
  const [mode, setMode] = useState<"CATALOG" | "MANUAL">("CATALOG");
  const [discount, setDiscount] = useState<0 | 5 | 10 | 20>(0);
  const [manualPrice, setManualPrice] = useState("");
  const selected = catalog.data?.items.find((item) => item.id === itemId);
  const quantityError = validateDecimalText(quantity, 3);
  const manualError = mode === "MANUAL" ? validateDecimalText(manualPrice, 2) : null;
  const draft: OrderPreviewInput | null = selected && selected.grossPrice
    && !quantityError && !manualError ? {
      pricingMode: mode, discountPercent: mode === "MANUAL" ? 0 : discount,
      items: [{ catalogItemId: selected.id, catalogVersion: selected.version,
        quantity: asWireDecimal(quantity, 3),
        ...(mode === "MANUAL" ? { unitPriceGross: asWireDecimal(manualPrice, 2) } : {}) }],
    } : null;

  return <section className="order-preview" aria-labelledby="order-preview-title">
    <p className="eyebrow">معاينة فقط</p>
    <h1 id="order-preview-title">معاينة سعر طلب</h1>
    <p>اختر صنفاً نشطاً لمعاينة السعر. لا يوجد زر حفظ أو إصدار في هذه الشاشة.</p>
    {catalog.isPending && <p role="status">جارٍ تحميل الأصناف المتاحة…</p>}
    {catalog.isError && <p role="alert">تعذر تحميل الأصناف المتاحة للطلب.</p>}
    {catalog.isSuccess && catalog.data.items.length === 0 &&
      <p role="status">لا توجد أصناف نشطة بسعر معتمد بعد.</p>}
    {catalog.isSuccess && catalog.data.items.length > 0 && <div className="order-preview__fields">
      <SelectField label="المنتج أو الخدمة" value={itemId}
        options={catalog.data.items.map((item) => ({ value: item.id, label: item.nameAr }))}
        onChange={(value) => { setItemId(value); setManualPrice(""); }} />
      <DecimalField label="الكمية" value={quantity} scale={3} error={quantityError}
        onChange={setQuantity} />
      <SelectField label="طريقة التسعير" value={mode} options={[
        { value: "CATALOG", label: "سعر الكتالوج" },
        { value: "MANUAL", label: "سعر يدوي" },
      ]} onChange={(value) => {
        setMode(value as "CATALOG" | "MANUAL");
        setDiscount(0); setManualPrice("");
      }} />
      {mode === "CATALOG" ? <SelectField label="الخصم" value={String(discount)}
        options={[0, 5, 10, 20].map((value) => ({ value: String(value), label: `${value}٪` }))}
        onChange={(value) => setDiscount(Number(value) as 0 | 5 | 10 | 20)} />
        : <DecimalField label="سعر الوحدة اليدوي الشامل للضريبة (ر.س)"
          value={manualPrice} scale={2} error={manualError} onChange={setManualPrice} />}
      {selected && <p>سعر الكتالوج المرجعي: {selected.grossPrice} ر.س — نسخة {selected.version}</p>}
    </div>}
    <PriceSummary draft={draft} />
  </section>;
}
