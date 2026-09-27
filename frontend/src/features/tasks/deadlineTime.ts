export function deadlineLabel(deadline: string, now = Date.now()): string {
  const remaining = new Date(deadline).getTime() - now;
  if (!Number.isFinite(remaining)) return "موعد غير صالح";
  const minutes = Math.ceil(Math.abs(remaining) / 60_000);
  const hours = Math.floor(minutes / 60);
  const detail = `${hours} س ${minutes % 60} د`;
  return remaining < 0 ? `متأخرة ${detail}` : `متبقي ${detail}`;
}
