import assert from "node:assert/strict";
import test from "node:test";
import { groupCatalogByUsage } from "../src/features/orders/catalogUsage.ts";

test("catalog choices follow saved order usage, then Arabic names for ties", () => {
  const item = (id, nameAr, categoryId, categoryNameAr, usageCount,
    categoryUsageCount) => ({ id, nameAr, categoryId, categoryNameAr,
    usageCount, categoryUsageCount });
  const groups = groupCatalogByUsage([
    item("i1", "ب", "c1", "الطباعة", 1, 4),
    item("i2", "أ", "c1", "الطباعة", 3, 4),
    item("i3", "ج", "c2", "التصميم", 2, 8),
    item("i4", "د", "c3", "التركيب", 0, 0),
  ]);
  assert.deepEqual(groups.categories.map(({ value }) => value), ["c2", "c1", "c3"]);
  assert.deepEqual(groups.itemsByCategory.get("c1").map(({ id }) => id), ["i2", "i1"]);
  const tied = groupCatalogByUsage([
    item("b", "ب", "c", "اختبار", 1, 1),
    item("a", "أ", "c", "اختبار", 1, 1),
  ]);
  assert.deepEqual(tied.itemsByCategory.get("c").map(({ id }) => id), ["a", "b"]);
});
