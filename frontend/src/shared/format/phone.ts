import { normalizeDigits } from "./digits.ts";

const MOBILE_PATTERN = /^05[0-9]{8}$/;

/** Empty optional mobile is null; every supplied value must be ten ASCII digits. */
export function parseOptionalMobile(raw: string | null | undefined): string | null {
  if (raw == null || raw.trim() === "") return null;
  const value = normalizeDigits(raw.trim());
  if (!MOBILE_PATTERN.test(value)) {
    throw new Error("رقم الجوال يجب أن يتكون من ١٠ أرقام ويبدأ بـ 05.");
  }
  return value;
}

export function formatMobile(value: string | null | undefined): string {
  if (value == null || value === "") return "";
  const normalized = parseOptionalMobile(value);
  if (!normalized) return "";
  return `${normalized.slice(0, 3)} ${normalized.slice(3, 6)} ${normalized.slice(6)}`;
}
