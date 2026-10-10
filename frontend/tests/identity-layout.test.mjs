import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { ar } from "../src/shared/i18n/ar.ts";
import { brandAssets } from "../src/shared/assets/brand.ts";

const kb = readFileSync(new URL("../../docs/KNOWLEDGE_BASE.md", import.meta.url), "utf8");
const css = readFileSync(new URL("../src/app/styles.css", import.meta.url), "utf8");
const tokens = readFileSync(new URL("../src/shared/styles/tokens.css", import.meta.url), "utf8");
const layout = readFileSync(new URL("../src/app/Layout.tsx", import.meta.url), "utf8");

test("documented business vocabulary matches the adopted implementation KB", () => {
  // Revision 2.1 documents business wording, not every interface/helper string
  // or the superseded navigation-table layout. Preserve the executable labels.
  for (const label of Object.values(ar.orderStatus)) assert.ok(kb.includes(label), label);
  for (const key of ["created", "inProgress", "completed", "failed"]) {
    assert.ok(kb.includes(ar.taskStatus[key]), ar.taskStatus[key]);
  }
  for (const key of ["orders", "tasks", "orderReviews"]) {
    assert.ok(kb.includes(ar.navigation[key]), ar.navigation[key]);
  }
  assert.equal(ar.app, "نظام رواد لإدارة الطلبات والمهام");
});

test("UI colors and local font retain the supplied full-color app mark", () => {
  for (const color of ["#21194d", "#4be0cf", "#ae3ff2", "#f6f7fb", "#20243a", "#e3e5ef"]) {
    assert.ok(tokens.includes(color), color);
  }
  assert.match(tokens, /\/assets\/fonts\/Almarai-Regular\.ttf/);
  assert.match(tokens, /\/assets\/fonts\/Almarai-Bold\.ttf/);
  assert.equal(brandAssets.fullColor, null);
  assert.equal(brandAssets.fullMonochrome, null);
  assert.equal(brandAssets.monogram, "/assets/logos/rowad-mark.png");
  assert.equal(brandAssets.minimumScreenWidthPx, 120);
  assert.equal(brandAssets.minimumPrintWidthMm, 35);
  assert.match(css, /\.brand__logo\s*\{[^}]*min-width:\s*120px;/s);
  assert.match(css, /@media print\s*\{\s*\.brand__logo\s*\{[^}]*min-width:\s*35mm;/s);
});

test("sidebar starts collapsed, toggles accessibly and uses artwork-derived gradient colors", () => {
  assert.match(layout, /useState\(false\)/);
  assert.match(layout, /aria-expanded=\{sidebarExpanded\}/);
  assert.match(layout, /onClick=\{\(\) => setSidebarExpanded/);
  assert.match(layout, /توسيع القائمة الجانبية/);
  assert.match(layout, /طي القائمة الجانبية/);
  assert.match(tokens, /--brand-violet:\s*#aa42fc/);
  assert.match(tokens, /--brand-blue:\s*#61a5fc/);
  assert.match(tokens, /--brand-cyan:\s*#37d7ee/);
  assert.match(css, /\.sidebar\s*\{[^}]*linear-gradient\(/s);
  assert.match(css, /\.topbar\s*\{[^}]*linear-gradient\(/s);
  assert.match(css, /\.app-shell--expanded \.sidebar/);
  assert.match(css, /\.app-shell--collapsed \.navigation/);
});
