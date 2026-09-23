import assert from "node:assert/strict";
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

const dist = fileURLToPath(new URL("../dist/", import.meta.url));

test("production HTML and CSS reference only bundled assets", () => {
  const html = readFileSync(join(dist, "index.html"), "utf8");
  assert.match(html, /<html lang="ar" dir="rtl">/);
  assert.doesNotMatch(html, /lang="en"/);

  for (const [, reference] of html.matchAll(/(?:src|href)="([^"]+)"/g)) {
    assert.doesNotMatch(reference, /^https?:\/\//i);
    if (reference.startsWith("/")) {
      assert.ok(existsSync(join(dist, reference.slice(1))), reference);
    }
  }

  for (const filename of readdirSync(join(dist, "assets"))) {
    if (!filename.endsWith(".css")) continue;
    const css = readFileSync(join(dist, "assets", filename), "utf8");
    for (const [, reference] of css.matchAll(/url\(["']?([^"')]+)["']?\)/g)) {
      assert.doesNotMatch(reference, /^https?:\/\//i);
      if (reference.startsWith("/")) {
        assert.ok(existsSync(join(dist, reference.slice(1))), reference);
      }
    }
  }

  assert.ok(existsSync(join(dist, "assets", "icons", "info.svg")));
  assert.ok(existsSync(join(dist, "assets", "logos", "rowad-mark.png")));
  assert.ok(existsSync(join(dist, "assets", "fonts", "Almarai-Regular.ttf")));
  assert.ok(existsSync(join(dist, "assets", "fonts", "Almarai-Bold.ttf")));
  assert.ok(existsSync(join(dist, "assets", "fonts", "OFL.txt")));
});
