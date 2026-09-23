import { MAX_PAGE_SIZE, pageCount } from "../filters/listFilters.ts";

export type PageResult<T> = {
  items: T[]; page: number; size: number; totalElements: number;
};

/** Check transport shape before a generic list renders server-provided rows. */
export function requirePageResult<T>(value: PageResult<T>, requestedPage: number,
  requestedSize: number): PageResult<T> {
  if (!value || !Array.isArray(value.items) ||
      !Number.isSafeInteger(value.page) || value.page !== requestedPage ||
      !Number.isSafeInteger(value.size) || value.size !== requestedSize ||
      value.size < 1 || value.size > MAX_PAGE_SIZE ||
      !Number.isSafeInteger(value.totalElements) || value.totalElements < 0 ||
      value.items.length > value.size || value.items.length > value.totalElements ||
      (value.totalElements === 0 && value.items.length > 0)) {
    throw new Error("استجابة القائمة غير صالحة");
  }
  return value;
}

export { pageCount };
