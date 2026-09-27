import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { createCatalogItem, listCatalogCategories, listCatalogItems,
  retireOrDeleteCatalogItem, updateCatalogItem } from "../src/features/catalog/catalogApi.ts";

test("catalog requests carry server filters, exact decimal strings and entity versions", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  const item = { id: "test-item", nameAr: "طباعة", categoryId: "test-category",
    categoryCode: "PRINTING", categoryNameAr: "الطباعة", kind: "PRODUCT",
    unit: "قطعة", grossPrice: "12.50", active: true, version: 3 };
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") return Response.json(
      { headerName: "X-CSRF-TOKEN", token: "catalog-test-token" });
    if (path === "/api/v1/catalog/categories") return Response.json([
      { id: "test-category", code: "PRINTING", nameAr: "الطباعة" }]);
    if (String(path).startsWith("/api/v1/catalog/items?")) return Response.json(
      { items: [item], page: 0, size: 25, totalElements: 1 });
    if (init.method === "DELETE") return new Response(null, { status: 204 });
    return Response.json(item);
  };
  try {
    const listed = await listCatalogItems(0, 25, "طباعة", "inactive");
    assert.equal(listed.totalElements, 1);
    assert.deepEqual(listed.items[0].options, []);
    assert.equal((await listCatalogCategories())[0].nameAr, "الطباعة");
    const input = { nameAr: "طباعة", categoryId: "test-category", kind: "PRODUCT",
      unit: "قطعة", grossPrice: "12.50", active: true };
    await createCatalogItem(input);
    await updateCatalogItem(item, input);
    await retireOrDeleteCatalogItem(item);
    const listUrl = new URL(calls[0].path, "http://local.test");
    assert.equal(listUrl.searchParams.get("status"), "inactive");
    assert.equal(listUrl.searchParams.get("search"), "طباعة");
    assert.equal(calls[3].init.method, "POST");
    assert.equal(JSON.parse(calls[3].init.body).grossPrice, "12.50");
    assert.equal(calls[4].init.headers.get("If-Match"), '"3"');
    assert.equal(calls[5].init.headers.get("If-Match"), '"3"');
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});
