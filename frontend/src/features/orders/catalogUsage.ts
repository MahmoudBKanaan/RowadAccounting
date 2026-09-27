import type { CatalogItem } from "../catalog/catalogApi.ts";

function compareChoices(a: { label: string; value: string; usageCount: number },
  b: { label: string; value: string; usageCount: number }) {
  return b.usageCount - a.usageCount || a.label.localeCompare(b.label, "ar")
    || a.value.localeCompare(b.value);
}

export function groupCatalogByUsage(catalog: CatalogItem[]) {
  const categories = new Map<string, { value: string; label: string; usageCount: number }>();
  const itemsByCategory = new Map<string, CatalogItem[]>();
  const itemsById = new Map<string, CatalogItem>();
  for (const item of catalog) {
    const current = categories.get(item.categoryId);
    categories.set(item.categoryId, { value: item.categoryId,
      label: item.categoryNameAr,
      usageCount: Math.max(current?.usageCount ?? 0, item.categoryUsageCount) });
    const group = itemsByCategory.get(item.categoryId) ?? [];
    group.push(item);
    itemsByCategory.set(item.categoryId, group);
    itemsById.set(item.id, item);
  }
  for (const items of itemsByCategory.values()) items.sort((a, b) => compareChoices(
    { value: a.id, label: a.nameAr, usageCount: a.usageCount },
    { value: b.id, label: b.nameAr, usageCount: b.usageCount }));
  return { categories: Array.from(categories.values()).sort(compareChoices),
    itemsByCategory, itemsById };
}
