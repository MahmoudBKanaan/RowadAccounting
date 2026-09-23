import { normalizeDigits } from "./digits.ts";

const DECIMAL = /^-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?$/;

/** Accept the Arabic decimal separator only in numeric entry, not in stored money. */
export function normalizeDecimalInput(raw: string): string {
  return normalizeDigits(raw).replace(/\u066b/g, ".");
}

/** Validate entered decimal text without binary floating-point conversion. */
export function validateDecimalText(raw: string, scale: 2 | 3,
  required = true, positive = true): string | null {
  const value = normalizeDecimalInput(raw.trim());
  if (!value) return required ? "القيمة مطلوبة" : null;
  if (!DECIMAL.test(value)) return "أدخل رقماً عشرياً صالحاً";
  const fraction = value.split(".")[1] ?? "";
  if (fraction.length > scale) return `يسمح بحد أقصى ${scale} خانات عشرية`;
  if (positive && (value.startsWith("-") || /^0(?:\.0+)?$/.test(value))) {
    return "يجب أن تكون القيمة أكبر من صفر";
  }
  return null;
}

/** Display an exact server decimal string. Do not round or recalculate totals. */
export function formatMoney(value: string): string {
  if (!/^-?(?:0|[1-9][0-9]*)\.[0-9]{2}$/.test(value)) {
    throw new Error("قيمة مالية غير صالحة للعرض");
  }
  const [integer, fraction] = value.split(".");
  return `${integer.replace(/\B(?=(\d{3})+(?!\d))/g, ",")}.${fraction}`;
}

export const sarSymbol = "ر.س";
