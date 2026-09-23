import { useEffect, useRef, useState } from "react";
import { formatMoney, sarSymbol } from "../../shared/format/money";
import { fetchOrderPreview, type OrderPreview, type OrderPreviewInput } from "./previewApi";

type Result = { key: string; preview: OrderPreview };

/** The displayed amounts are exclusively the last confirmed response for this exact draft. */
export function PriceSummary({ draft }: { draft: OrderPreviewInput | null }) {
  const key = draft ? JSON.stringify(draft) : null;
  const current = useRef(0);
  const [result, setResult] = useState<Result | null>(null);
  const [error, setError] = useState<{ key: string; message: string } | null>(null);

  useEffect(() => {
    const generation = ++current.current;
    if (!draft || !key) return;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      void fetchOrderPreview(draft, controller.signal).then((preview) => {
        if (generation === current.current) {
          setResult({ key, preview }); setError(null);
        }
      }).catch((failure: unknown) => {
        if (controller.signal.aborted || generation !== current.current) return;
        setResult(null);
        setError({ key, message: failure instanceof Error
          ? failure.message : "تعذرت معاينة السعر من الخادم." });
      });
    }, 300);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [key]);

  const confirmed = result?.key === key ? result.preview : null;
  const activeError = error?.key === key ? error.message : "";
  const waiting = Boolean(draft && !confirmed && !activeError);
  const money = (value: string) => `${formatMoney(value)} ${sarSymbol}`;
  return <section className="price-summary" aria-labelledby="price-summary-title">
    <h2 id="price-summary-title">ملخص السعر المعتمد من الخادم</h2>
    <p>هذه معاينة فقط. لم يُحفظ طلب أو تُصدر فاتورة أو يُسجّل دفع.</p>
    {!draft && <p role="status">اختر صنفاً وأدخل بيانات تسعير صالحة للمعاينة.</p>}
    {waiting && <p role="status">جارٍ حساب المعاينة من الخادم…</p>}
    {!waiting && activeError && <p role="alert">{activeError} لم تُحفظ أي عملية.</p>}
    {confirmed && <div aria-live="polite">
      <p role="status">معاينة مؤكدة من الخادم؛ ليست طلباً محفوظاً.</p>
      <dl>
        <div><dt>قبل الخصم</dt><dd>{money(confirmed.totalBeforeDiscount)}</dd></div>
        <div><dt>الخصم</dt><dd>{money(confirmed.discountAmount)}</dd></div>
        <div><dt>الصافي</dt><dd>{money(confirmed.netAmount)}</dd></div>
        <div><dt>ضريبة القيمة المضافة</dt><dd>{money(confirmed.vatAmount)}</dd></div>
        <div><dt>الإجمالي الشامل</dt><dd>{money(confirmed.grossTotal)}</dd></div>
      </dl>
      <ul>{confirmed.lines.map((line) => <li key={line.position}>
        {line.nameAr} — {line.quantity} {line.unit} — {money(line.grossAfterDiscount)}
        <small> نسخة الكتالوج: {line.catalogVersion}</small>
      </li>)}</ul>
    </div>}
  </section>;
}
