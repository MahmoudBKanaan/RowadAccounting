import assert from "node:assert/strict";
import test from "node:test";
import { parseListFilters, pageCount } from "../src/shared/filters/listFilters.ts";
import { requirePageResult } from "../src/shared/tables/page.ts";

test("URL list filters default to 25 and never request more than 100 rows", () => {
  assert.deepEqual(parseListFilters(""), { page: 0, size: 25, search: "" });
  assert.deepEqual(parseListFilters("?page=2&size=100&search=%D8%B1%D9%88%D8%A7%D8%AF"),
    { page: 2, size: 100, search: "رواد" });
  assert.equal(parseListFilters("?page=-1&size=999").page, 0);
  assert.equal(parseListFilters("?page=-1&size=999").size, 100);
  assert.equal(parseListFilters("?size=50").size, 50);
  assert.equal(parseListFilters("?size=75").size, 25);
  assert.equal(parseListFilters("?page=oops").page, 0);
});

test("pagination uses server totals and rejects inconsistent payloads", () => {
  assert.equal(pageCount(0, 25), 1);
  assert.equal(pageCount(26, 25), 2);
  assert.equal(pageCount(100, 100), 1);
  const response = { items: [{ id: "one" }], page: 1, size: 25, totalElements: 26 };
  assert.equal(requirePageResult(response, 1, 25), response);
  assert.throws(() => requirePageResult(response, 0, 25), /استجابة القائمة/);
  assert.throws(() => requirePageResult({ ...response, size: 101 }, 1, 101), /استجابة القائمة/);
  assert.throws(() => requirePageResult({ ...response, totalElements: -1 }, 1, 25), /استجابة القائمة/);
  assert.throws(() => requirePageResult({ ...response, totalElements: 0 }, 1, 25), /استجابة القائمة/);
});
