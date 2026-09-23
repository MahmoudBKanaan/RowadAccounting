import assert from "node:assert/strict";
import test from "node:test";
import { normalizeDigits } from "../src/shared/format/digits.ts";
import { parseOptionalMobile, formatMobile } from "../src/shared/format/phone.ts";
import { normalizeDecimalInput, validateDecimalText, formatMoney, sarSymbol } from "../src/shared/format/money.ts";
import { formatRiyadhDate, formatRiyadhDateTime } from "../src/shared/format/dates.ts";
import { orderNumberText } from "../src/shared/format/orderNumber.ts";

test("Arabic-Indic and Persian digits normalize without translating surrounding text", () => {
  assert.equal(normalizeDigits("اسم ٠٥١٢٣٤٥٦٧٨ / ۰۱۲۳.psd"),
    "اسم 0512345678 / 0123.psd");
  assert.equal(normalizeDigits("لوحة-١٢.ai"), "لوحة-12.ai");
});

test("optional mobiles keep leading zero, reject partials and display grouped ASCII digits", () => {
  assert.equal(parseOptionalMobile(""), null);
  assert.equal(parseOptionalMobile("  "), null);
  assert.equal(parseOptionalMobile(null), null);
  assert.equal(parseOptionalMobile("٠٥١٢٣٤٥٦٧٨"), "0512345678");
  assert.equal(parseOptionalMobile("۰۵۱۲۳۴۵۶۷۸"), "0512345678");
  assert.equal(formatMobile("0512345678"), "051 234 5678");
  assert.equal(formatMobile(null), "");
  for (const invalid of ["051234567", "05123456789", "5512345678", "05x2345678",
    "051 234 5678"]) assert.throws(() => parseOptionalMobile(invalid), /رقم الجوال/);
});

test("order numbers remain eight-character identifiers, including leading zeros", () => {
  assert.equal(orderNumberText("00000000"), "00000000");
  assert.equal(orderNumberText("00000042"), "00000042");
  assert.throws(() => orderNumberText("42"), /رقم طلب/);
  assert.throws(() => orderNumberText("٤٢"), /رقم طلب/);
});

test("decimal validation respects precision and formatter never changes server cents", () => {
  assert.equal(normalizeDecimalInput("٢٫٥"), "2.5");
  assert.equal(validateDecimalText("٢٫٥", 3), null);
  assert.equal(validateDecimalText("٢.٥٠٠", 3), null);
  assert.equal(validateDecimalText("٢.٥٠٠٠", 3), "يسمح بحد أقصى 3 خانات عشرية");
  assert.equal(validateDecimalText("٠.٠٠", 2), "يجب أن تكون القيمة أكبر من صفر");
  assert.equal(validateDecimalText("", 2, false), null);
  assert.equal(formatMoney("12345678901234567890.07"), "12,345,678,901,234,567,890.07");
  assert.equal(formatMoney("0.01"), "0.01");
  assert.equal(sarSymbol, "ر.س");
  assert.throws(() => formatMoney("1.005"), /قيمة مالية/);
});

test("Riyadh dates use Gregorian year and Latin numerals across local midnight", () => {
  const value = "2026-09-21T22:15:00Z";
  const date = formatRiyadhDate(value);
  const dateTime = formatRiyadhDateTime(value);
  assert.equal(date, "2026/09/22");
  assert.equal(dateTime, "2026/09/22 01:15");
  assert.doesNotMatch(dateTime, /[\u0660-\u0669\u06f0-\u06f9]/);
  assert.doesNotMatch(dateTime, /[\u200e\u200f\u061c]/);
  assert.throws(() => formatRiyadhDateTime("2026-09-21"), /تاريخ أو وقت/);
});
