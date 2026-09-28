import { useEffect, useMemo, useRef, type ReactNode } from "react";
import { ApiError } from "../api/client";
import { pageCount, type PageResult } from "./page";
import { PAGE_SIZE_OPTIONS } from "../filters/listFilters";
import "./tables.css";

export type TableColumn<T> = {
  key: string; heading: string; render: (item: T) => ReactNode;
  className?: string;
};

export function ListFeedback({ pending, error, empty, onRetry, emptyMessage = "لا توجد نتائج مطابقة." }:
  { pending: boolean; error: unknown; empty: boolean; onRetry?: () => void;
    emptyMessage?: string }) {
  if (pending) return <div className="list-feedback" role="status">جارٍ تحميل البيانات…</div>;
  if (error) {
    const conflict = error instanceof ApiError && error.status === 409;
    const message = error instanceof ApiError ? error.message
      : "تعذر تحميل البيانات. تحقق من الاتصال وحاول مرة أخرى.";
    return <div className={`list-feedback ${conflict ? "list-feedback--conflict" : "list-feedback--error"}`}
      role="alert"><strong>{conflict ? "تغيرت البيانات أثناء العرض" : "تعذر عرض البيانات"}</strong>
      <span>{message}</span>
      {onRetry && <button type="button" onClick={onRetry}>
        {conflict ? "تحديث القائمة" : "إعادة المحاولة"}</button>}</div>;
  }
  if (empty) return <div className="list-feedback" role="status">{emptyMessage}</div>;
  return null;
}

export function Pagination({ page, size, totalElements, pending = false, onPageChange,
  onSizeChange }: { page: number; size: number; totalElements: number; pending?: boolean;
  onPageChange: (page: number) => void; onSizeChange: (size: number) => void }) {
  const count = pageCount(totalElements, size);
  return <nav className="table-pagination" aria-label="ترقيم صفحات القائمة">
    <span>إجمالي النتائج: {totalElements}</span>
    <div className="table-pagination__controls">
      <label>عدد الصفوف <select value={size} onChange={(event) => onSizeChange(Number(event.target.value))}
        aria-label="عدد الصفوف في الصفحة">
        {PAGE_SIZE_OPTIONS.map((value) => <option key={value} value={value}>{value}</option>)}
      </select></label>
      <button type="button" disabled={pending || page === 0} onClick={() => onPageChange(page - 1)}>
        السابق</button>
      <span aria-live="polite">الصفحة {page + 1} من {count}</span>
      <button type="button" disabled={pending || page + 1 >= count}
        onClick={() => onPageChange(page + 1)}>التالي</button>
    </div>
  </nav>;
}

export function PaginatedTable<T>({ caption, columns, pageData, page, size, pending, error,
  onRetry, onPageChange, onSizeChange, rowKey, emptyMessage, className, mobileCards = false }:
  { caption: string; columns: readonly TableColumn<T>[]; pageData?: PageResult<T>;
    page: number; size: number; pending: boolean; error: unknown;
    onRetry?: () => void; onPageChange: (page: number) => void;
    onSizeChange: (size: number) => void; rowKey: (item: T) => string;
    emptyMessage?: string; className?: string; mobileCards?: boolean }) {
  const focusAfterNavigation = useRef(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const tableRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (focusAfterNavigation.current && !pending && !error) {
      (tableRef.current ?? rootRef.current)?.focus();
      focusAfterNavigation.current = false;
    }
  }, [pageData, pending, error]);
  const rows = !pending && !error ? pageData?.items ?? [] : [];
  const renderedRows = useMemo(() => rows.map((item) =>
    <tr key={rowKey(item)}>{columns.map((column) =>
      <td key={column.key} className={column.className}>
        {mobileCards && <span className="paginated-table__cell-label">{column.heading}</span>}
        <div className="paginated-table__value">{column.render(item)}</div></td>)}</tr>),
  [rows, columns, rowKey, mobileCards]);
  return <div className="paginated-table" ref={rootRef} tabIndex={-1} aria-label={caption}>
    <ListFeedback pending={pending} error={error} empty={!rows.length} onRetry={onRetry}
      emptyMessage={emptyMessage} />
    {rows.length > 0 && <div className="paginated-table__scroll" ref={tableRef} role="region"
      aria-label={caption} tabIndex={0}>
      <table className={className}><caption className="visually-hidden">{caption}</caption>
        <thead><tr>{columns.map((column) => <th key={column.key} scope="col"
          className={column.className}>{column.heading}</th>)}</tr></thead>
        <tbody>{renderedRows}</tbody>
      </table>
    </div>}
    <Pagination page={page} size={size} totalElements={pageData?.totalElements ?? 0}
      pending={pending || Boolean(error)} onPageChange={(next) => {
        focusAfterNavigation.current = true; onPageChange(next);
      }} onSizeChange={(next) => {
        focusAfterNavigation.current = true; onSizeChange(next);
      }} />
  </div>;
}
