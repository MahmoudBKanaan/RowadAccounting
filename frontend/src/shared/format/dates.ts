const locale = "ar-SA-u-ca-gregory-nu-latn";
const timeZone = "Asia/Riyadh";
const instantPattern = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/i;

function instant(value: string): Date {
  if (!instantPattern.test(value)) throw new Error("تاريخ أو وقت غير صالح");
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) throw new Error("تاريخ أو وقت غير صالح");
  return parsed;
}

/** Explicit Riyadh zone and Gregorian calendar; independent of workstation settings. */
export function formatRiyadhDate(value: string): string {
  const parts = new Intl.DateTimeFormat(locale, { timeZone, year: "numeric", month: "2-digit",
    day: "2-digit" }).formatToParts(instant(value));
  const fields = Object.fromEntries(parts.map((part) => [part.type, part.value]));
  return `${fields.year}/${fields.month}/${fields.day}`;
}

export function formatRiyadhDateTime(value: string): string {
  const parts = new Intl.DateTimeFormat(locale, { timeZone, year: "numeric", month: "2-digit",
    day: "2-digit", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })
    .formatToParts(instant(value));
  const fields = Object.fromEntries(parts.map((part) => [part.type, part.value]));
  return `${fields.year}/${fields.month}/${fields.day} ${fields.hour}:${fields.minute}`;
}
