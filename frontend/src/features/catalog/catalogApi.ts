import { apiRequest } from "../../shared/api/client.ts";
import { versionHeader } from "../../shared/api/commands.ts";
import { requirePageResult, type PageResult } from "../../shared/tables/page.ts";

export type CatalogKind = "PRODUCT" | "SERVICE";
export type CatalogStatus = "all" | "active" | "inactive";

export type CatalogItem = {
  id: string;
  nameAr: string;
  categoryId: string;
  categoryCode: string;
  categoryNameAr: string;
  kind: CatalogKind;
  unit: string;
  grossPrice: string | null;
  active: boolean;
  version: number;
  usageCount: number;
  categoryUsageCount: number;
  sourceCode: string | null;
  descriptionAr: string | null;
  materialAr: string | null;
  deliveryHours: number | null;
  warrantyAr: string | null;
  options: { id: string; labelAr: string;
    priceRule: "UNIT_ADD" | "ITEM_ADD" | "UNIT_REPLACE" | "PERCENT";
    priceValue: string; groupKey: string | null }[];
};

export type CatalogCategory = { id: string; code: string; nameAr: string };
export type CatalogInput = {
  nameAr: string;
  categoryId: string;
  kind: CatalogKind;
  unit: string;
  grossPrice: string | null;
  active: boolean;
};

export async function listCatalogItems(page: number, size: number, search: string,
  status: CatalogStatus, signal?: AbortSignal): Promise<PageResult<CatalogItem>> {
  const query = new URLSearchParams({ page: String(page), size: String(size), status });
  if (search.trim()) query.set("search", search.trim());
  const response = await apiRequest<PageResult<CatalogItem>>(
    `/api/v1/catalog/items?${query.toString()}`, { signal, activity: "background" });
  const result = requirePageResult(response, page, size);
  return { ...result, items: result.items.map((item) => ({
    ...item, options: Array.isArray(item.options) ? item.options : [],
  })) };
}

export function listCatalogCategories(signal?: AbortSignal): Promise<CatalogCategory[]> {
  return apiRequest<CatalogCategory[]>("/api/v1/catalog/categories",
    { signal, activity: "background" });
}

export function createCatalogItem(input: CatalogInput): Promise<CatalogItem> {
  return apiRequest<CatalogItem>("/api/v1/admin/catalog/items", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(input),
  });
}

export function updateCatalogItem(item: CatalogItem, input: CatalogInput): Promise<CatalogItem> {
  return apiRequest<CatalogItem>(`/api/v1/admin/catalog/items/${encodeURIComponent(item.id)}`, {
    method: "PUT", headers: { "Content-Type": "application/json", "If-Match": versionHeader(item.version) },
    body: JSON.stringify(input),
  });
}

/** The server retires a seed/linked item and deletes only an unused custom item. */
export function retireOrDeleteCatalogItem(item: CatalogItem): Promise<void> {
  return apiRequest<void>(`/api/v1/admin/catalog/items/${encodeURIComponent(item.id)}`, {
    method: "DELETE", headers: { "If-Match": versionHeader(item.version) },
  });
}
