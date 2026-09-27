import { useCallback, useEffect, useMemo, useState } from "react";
import { useSearchParams } from "react-router";
import { DEFAULT_PAGE_SIZE, PAGE_SIZE_OPTIONS, parseListFilters } from "./listFilters";

const NO_EXTRA_FILTERS: readonly string[] = [];

/** Keeps list navigation in the URL; arbitrary URL keys never become backend scopes. */
export function useListUrlFilters(allowedFilters: readonly string[] = NO_EXTRA_FILTERS) {
  const [params, setParams] = useSearchParams();
  const filters = useMemo(() => parseListFilters(params.toString()), [params]);
  const [searchInput, setSearchInput] = useState(filters.search);

  useEffect(() => { setSearchInput(filters.search); }, [filters.search]);

  const update = useCallback((change: Partial<{
    page: number; size: number; search: string;
  }>, replace = false) => {
    setParams((current) => {
      const next = new URLSearchParams(current);
      if (change.page !== undefined) {
        if (!Number.isSafeInteger(change.page) || change.page < 0) throw new Error("صفحة غير صالحة");
        if (change.page === 0) next.delete("page");
        else next.set("page", String(change.page));
      }
      if (change.size !== undefined) {
        if (!PAGE_SIZE_OPTIONS.includes(change.size as 25 | 50 | 100)) {
          throw new Error("حجم صفحة غير صالح");
        }
        if (change.size === DEFAULT_PAGE_SIZE) next.delete("size");
        else next.set("size", String(change.size));
        next.delete("page");
      }
      if (change.search !== undefined) {
        const value = change.search.trim().slice(0, 200);
        if (value) next.set("search", value);
        else next.delete("search");
        next.delete("page");
      }
      return next;
    }, { replace, preventScrollReset: true });
  }, [setParams]);

  useEffect(() => {
    if (searchInput.trim() === filters.search) return;
    const timer = window.setTimeout(() => update({ search: searchInput }, true), 350);
    return () => window.clearTimeout(timer);
  }, [searchInput, filters.search, update]);

  const submitSearch = useCallback(() => update({ search: searchInput }, true), [searchInput, update]);
  const setFilter = useCallback((key: string, value: string,
      clearKeys: readonly string[] = []) => {
    if ([key, ...clearKeys].some((candidate) =>
      !allowedFilters.includes(candidate) || ["page", "size", "search"].includes(candidate))) {
      throw new Error("مرشح قائمة غير صالح");
    }
    setParams((current) => {
      const next = new URLSearchParams(current);
      if (value.trim()) next.set(key, value.trim());
      else next.delete(key);
      for (const clearKey of clearKeys) next.delete(clearKey);
      next.delete("page");
      return next;
    }, { replace: true, preventScrollReset: true });
  }, [allowedFilters, setParams]);
  const resetFilters = useCallback(() => {
    setSearchInput("");
    setParams((current) => {
      const next = new URLSearchParams(current);
      next.delete("search");
      next.delete("page");
      for (const key of allowedFilters) next.delete(key);
      return next;
    }, { replace: true, preventScrollReset: true });
  }, [allowedFilters, setParams]);
  return {
    ...filters, searchInput, setSearchInput, submitSearch,
    extra: Object.fromEntries(allowedFilters.map((key) => [key, params.get(key) ?? ""])),
    setFilter, resetFilters,
    setPage: (page: number) => update({ page }),
    setSize: (size: number) => update({ size }),
    clearSearch: () => { setSearchInput(""); update({ search: "" }, true); },
  };
}
