export const taskDateRanges = [
  { value: "LAST_7_DAYS", label: "آخر 7 أيام" },
  { value: "TODAY", label: "اليوم" },
  { value: "LAST_30_DAYS", label: "آخر 30 يوماً" },
  { value: "ALL", label: "كل التواريخ" },
] as const;

export type TaskDateRange = (typeof taskDateRanges)[number]["value"];

const dayMs = 24 * 60 * 60 * 1000;
const riyadhOffsetMs = 3 * 60 * 60 * 1000;

/** Riyadh has a fixed UTC+03:00 offset; return its current calendar day. */
export function riyadhCalendarDay(now = new Date()): string {
  return new Date(now.getTime() + riyadhOffsetMs).toISOString().slice(0, 10);
}

/** Inclusive start and exclusive end for task creation dates. */
export function taskCreatedBounds(range: TaskDateRange, today: string):
    { createdFrom?: string; createdTo?: string } {
  if (range === "ALL") return {};
  const days = range === "TODAY" ? 1 : range === "LAST_30_DAYS" ? 30 : 7;
  const startOfToday = Date.parse(`${today}T00:00:00+03:00`);
  return {
    createdFrom: new Date(startOfToday - (days - 1) * dayMs).toISOString(),
    createdTo: new Date(startOfToday + dayMs).toISOString(),
  };
}
