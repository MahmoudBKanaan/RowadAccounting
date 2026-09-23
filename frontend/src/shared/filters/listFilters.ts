export const DEFAULT_PAGE_SIZE = 25;
export const MAX_PAGE_SIZE = 100;
export const PAGE_SIZE_OPTIONS = [25, 50, 100] as const;

export type ListFilters = { page: number; size: number; search: string };

function boundedInteger(raw: string | null, fallback: number, minimum: number, maximum: number) {
  if (raw === null || !/^[0-9]+$/.test(raw)) return fallback;
  const value = Number(raw);
  if (!Number.isSafeInteger(value)) return fallback;
  return Math.min(Math.max(value, minimum), maximum);
}

/** URL values are presentation inputs, never an authorization scope. */
export function parseListFilters(search: string): ListFilters {
  const query = new URLSearchParams(search);
  const requestedSize = boundedInteger(query.get("size"), DEFAULT_PAGE_SIZE, 1, MAX_PAGE_SIZE);
  return {
    page: boundedInteger(query.get("page"), 0, 0, 1_000_000),
    size: PAGE_SIZE_OPTIONS.includes(requestedSize as 25 | 50 | 100)
      ? requestedSize : DEFAULT_PAGE_SIZE,
    search: (query.get("search") ?? "").slice(0, 200),
  };
}

export function pageCount(totalElements: number, size: number): number {
  if (!Number.isSafeInteger(totalElements) || totalElements < 0 ||
      !Number.isSafeInteger(size) || size < 1 || size > MAX_PAGE_SIZE) {
    throw new Error("بيانات ترقيم الصفحات غير صالحة");
  }
  return Math.max(1, Math.ceil(totalElements / size));
}
