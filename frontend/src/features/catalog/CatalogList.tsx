import { useEffect, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { ApiError } from "../../shared/api/client";
import { uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { ConflictNotice } from "../../shared/components/ConflictNotice";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { LtrValue } from "../../shared/format/identifiers";
import { formatMoney, sarSymbol } from "../../shared/format/money";
import { ConfirmationDialog } from "../../shared/forms/ConfirmationDialog";
import { SelectField } from "../../shared/forms/Fields";
import { SearchFilter } from "../../shared/filters/SearchFilter";
import { useListUrlFilters } from "../../shared/filters/useListUrlFilters";
import { PaginatedTable, type TableColumn } from "../../shared/tables/PaginatedTable";
import { pageCount } from "../../shared/tables/page";
import { CatalogEditor, draftFromItem, type CatalogDraft } from "./CatalogEditor";
import { createCatalogItem, listCatalogCategories, listCatalogItems,
  retireOrDeleteCatalogItem, updateCatalogItem, type CatalogItem,
  type CatalogStatus } from "./catalogApi";
import "./catalog.css";

const FILTER_KEYS = ["state"] as const;
const validStatus = (value: string): CatalogStatus =>
  value === "active" || value === "inactive" ? value : "all";
const failureMessage = (failure: unknown) => failure instanceof Error
  ? failure.message : "تعذر إكمال العملية. حاول مرة أخرى.";

export function CatalogList() {
  const { me } = useSession();
  const queryClient = useQueryClient();
  const filters = useListUrlFilters(FILTER_KEYS);
  const status = validStatus(filters.extra.state);
  const writable = useConnectionState() === "online";
  const [draft, setDraft] = useState<CatalogDraft | null>(null);
  const [retiring, setRetiring] = useState<CatalogItem | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [needsRefresh, setNeedsRefresh] = useState(false);
  const [notice, setNotice] = useState("");

  // A small all-items read proves management access before rendering any editor.
  // It remains 403 until the project owner resolves decision 00.02.
  const access = useQuery({ queryKey: ["catalog-manage-access", me?.id],
    queryFn: ({ signal }) => listCatalogItems(0, 1, "", "all", signal),
    enabled: Boolean(me), retry: false });
  const allowed = access.isSuccess;
  const items = useQuery({ queryKey: ["catalog-items", me?.id, filters.page,
      filters.size, filters.search, status],
    queryFn: ({ signal }) => listCatalogItems(filters.page, filters.size,
      filters.search, status, signal), enabled: allowed, retry: false });
  const categories = useQuery({ queryKey: ["catalog-categories", me?.id],
    queryFn: ({ signal }) => listCatalogCategories(signal), enabled: allowed, retry: false });

  useEffect(() => {
    if (items.data && filters.page >= pageCount(items.data.totalElements, filters.size)) {
      filters.setPage(pageCount(items.data.totalElements, filters.size) - 1);
    }
  }, [items.data, filters.page, filters.size, filters.setPage]);

  async function refresh() {
    await queryClient.invalidateQueries({ queryKey: ["catalog-items"] });
    await queryClient.invalidateQueries({ queryKey: ["catalog-manage-access"] });
  }

  async function save() {
    if (!draft || !allowed) return;
    setBusy(true); setError(null); setNeedsRefresh(false); setNotice("");
    try {
      const input = { nameAr: draft.nameAr, categoryId: draft.categoryId, kind: draft.kind,
        unit: draft.unit, grossPrice: draft.grossPrice, active: draft.active };
      if (draft.original) await updateCatalogItem(draft.original, input);
      else await createCatalogItem(input);
      setDraft(null); setNotice("حُفظ الصنف في القائمة."); await refresh();
    } catch (failure) {
      setNeedsRefresh(uncertainMutationFailure(failure)
        || failure instanceof ApiError && failure.status === 409);
      setError(uncertainMutationFailure(failure)
        ? new Error("قد يكون الطلب قد نُفّذ رغم فقد الرد. لا تعِد إرساله؛ حدّث القائمة أولاً.")
        : failure);
    } finally { setBusy(false); }
  }

  async function retire() {
    if (!retiring || !allowed) return;
    setBusy(true); setError(null); setNeedsRefresh(false); setNotice("");
    try {
      await retireOrDeleteCatalogItem(retiring);
      setRetiring(null);
      setNotice("أُوقف الصنف المرتبط أو الأساسي، أو حُذف الصنف المخصص غير المستخدم.");
      await refresh();
    } catch (failure) {
      setNeedsRefresh(uncertainMutationFailure(failure)
        || failure instanceof ApiError && failure.status === 409);
      setError(uncertainMutationFailure(failure)
        ? new Error("قد تكون العملية نُفّذت رغم فقد الرد. حدّث القائمة قبل أي محاولة أخرى.")
        : failure);
    } finally { setBusy(false); }
  }

  function refreshAfterConflict() {
    setDraft(null); setRetiring(null); setError(null); setNeedsRefresh(false); void refresh();
  }

  const columns: TableColumn<CatalogItem>[] = [
    { key: "name", heading: "المنتج أو الخدمة", render: (item) => <strong>{item.nameAr}</strong> },
    { key: "category", heading: "الفئة", render: (item) => item.categoryNameAr },
    { key: "kind", heading: "التصنيف", render: (item) => item.kind === "PRODUCT" ? "منتج" : "خدمة" },
    { key: "unit", heading: "الوحدة", render: (item) => item.unit },
    { key: "price", heading: "السعر الشامل", render: (item) => item.grossPrice
      ? <><LtrValue>{formatMoney(item.grossPrice)}</LtrValue> {sarSymbol}</> : "لم يُحدد" },
    { key: "state", heading: "الحالة", render: (item) =>
      <StatusBadge status={item.active ? "active" : "inactive"} /> },
    { key: "actions", heading: "الإجراءات", render: (item) => <div className="catalog-actions">
      <button type="button" disabled={!writable} onClick={() => {
        setError(null); setNeedsRefresh(false); setDraft(draftFromItem(item)); }}>تعديل</button>
      <button type="button" disabled={!writable || !item.active} onClick={() => {
        setError(null); setNeedsRefresh(false); setDraft({ ...draftFromItem(item), active: false }); }}>إيقاف</button>
      <button type="button" disabled={!writable} onClick={() => {
        setError(null); setNeedsRefresh(false); setRetiring(item); }}>إيقاف أو حذف آمن</button>
    </div> },
  ];

  return <section className="catalog-page" aria-labelledby="catalog-title">
    <div className="catalog-heading"><div><p className="eyebrow">إدارة الكتالوج</p>
      <h1 id="catalog-title" tabIndex={-1} data-dialog-focus-fallback>المنتجات والخدمات</h1>
      <p>الأسعار شاملة الضريبة. تبقى الأصناف الأساسية بلا سعر وغير نشطة حتى تُضبط عمداً.</p>
    </div><button className="catalog-button" disabled={!allowed || !categories.data?.length || !writable}
      onClick={() => { setError(null); setNeedsRefresh(false); setDraft(draftFromItem(null)); }}>إضافة صنف</button></div>
    {access.isPending && <p role="status">جارٍ التحقق من صلاحية إدارة الكتالوج…</p>}
    {access.isError && <div className="catalog-blocked" role="alert">
      <strong>إدارة الكتالوج غير متاحة حالياً</strong>
      <p>{access.error instanceof ApiError && access.error.status === 403
        ? "الواجهة محفوظة دون تشغيل حتى يحدد مالك المشروع قاعدة تفويض إدارة الكتالوج. لم تُفعّل أي عملية تعديل."
        : failureMessage(access.error)}</p>
      <button type="button" onClick={() => { void access.refetch(); }}>إعادة التحقق</button>
    </div>}
    {allowed && <>
      {notice && <p className="catalog-notice" role="status">{notice}</p>}
      {error && !draft && !retiring && <p className="catalog-error" role="alert">
        {failureMessage(error)}</p>}
      <div className="catalog-filters">
        <SearchFilter label="ابحث باسم المنتج أو الخدمة" value={filters.searchInput}
          onChange={filters.setSearchInput} onSubmit={filters.submitSearch}
          onClear={filters.clearSearch} />
        <SelectField label="الحالة" value={status} options={[
          { value: "all", label: "الكل" }, { value: "active", label: "النشطة" },
          { value: "inactive", label: "غير النشطة" },
        ]} onChange={(value) => filters.setFilter("state", value)} />
      </div>
      {categories.isError && <p className="catalog-error" role="alert">
        {failureMessage(categories.error)}</p>}
      <PaginatedTable caption="قائمة المنتجات والخدمات" columns={columns}
        pageData={items.data} page={filters.page} size={filters.size}
        pending={items.isPending} error={items.error} onRetry={() => { void items.refetch(); }}
        onPageChange={filters.setPage} onSizeChange={filters.setSize}
        rowKey={(item) => item.id} emptyMessage="لا توجد أصناف مطابقة." className="catalog-table" />
    </>}
    {allowed && draft && <CatalogEditor draft={draft} categories={categories.data ?? []}
      busy={busy} writable={writable} error={error} needsRefresh={needsRefresh} onChange={setDraft}
      onClose={() => { setDraft(null); setError(null); }} onSave={save}
      onRefresh={refreshAfterConflict} />}
    {allowed && retiring && <ConfirmationDialog title="تأكيد إيقاف الصنف أو حذفه"
      confirmLabel="تأكيد" destructive busy={busy} confirmDisabled={!writable || needsRefresh}
      error={needsRefresh ? null
        : error ? failureMessage(error) : null}
      onCancel={() => { setRetiring(null); setError(null); }} onConfirm={retire}>
      <p>إذا كان «{retiring.nameAr}» صنفاً أساسياً أو مرتبطاً بطلب سابق، فسيُوقف فقط
        ويظل تاريخ الطلب محفوظاً. لا يُحذف نهائياً إلا الصنف المخصص غير المستخدم.</p>
      {needsRefresh && <ConflictNotice message={failureMessage(error)}
        onRefresh={refreshAfterConflict} />}
    </ConfirmationDialog>}
  </section>;
}
