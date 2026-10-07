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
      assert.ok(existsSync(join(dist, reference.split(/[?#]/, 1)[0].slice(1))), reference);
    }
  }

  for (const filename of readdirSync(join(dist, "assets"))) {
    if (!filename.endsWith(".css")) continue;
    const css = readFileSync(join(dist, "assets", filename), "utf8");
    for (const [, reference] of css.matchAll(/url\(["']?([^"')]+)["']?\)/g)) {
      assert.doesNotMatch(reference, /^https?:\/\//i);
      if (reference.startsWith("/")) {
        assert.ok(existsSync(join(dist, reference.split(/[?#]/, 1)[0].slice(1))), reference);
      }
    }
  }

  assert.ok(existsSync(join(dist, "assets", "icons", "info.svg")));
  assert.ok(existsSync(join(dist, "assets", "logos", "rowad-mark.png")));
  assert.ok(existsSync(join(dist, "assets", "fonts", "Almarai-Regular.ttf")));
  assert.ok(existsSync(join(dist, "assets", "fonts", "Almarai-Bold.ttf")));
  assert.ok(existsSync(join(dist, "assets", "fonts", "OFL.txt")));
});

test("all notification sounds are playable local PCM WAV assets", () => {
  for (const name of ["task-new.wav", "task-completed.wav", "task-failed.wav"]) {
    const path = join(dist, "assets", "sounds", name);
    assert.ok(existsSync(path), `Missing ${name}`);
    const wave = readFileSync(path);
    assert.equal(wave.toString("ascii", 0, 4), "RIFF", name);
    assert.equal(wave.readUInt32LE(4), wave.length - 8, name);
    assert.equal(wave.toString("ascii", 8, 12), "WAVE", name);
    assert.equal(wave.toString("ascii", 12, 16), "fmt ", name);
    assert.equal(wave.readUInt16LE(20), 1, name); // uncompressed PCM
    assert.equal(wave.readUInt16LE(22), 1, name); // mono
    assert.equal(wave.readUInt16LE(34), 16, name);
    assert.equal(wave.toString("ascii", 36, 40), "data", name);
    assert.equal(wave.readUInt32LE(40), wave.length - 44, name);
    const duration = wave.readUInt32LE(40) / wave.readUInt32LE(28);
    assert.equal(duration, 6, `${name} must play for exactly six seconds`);
    assert.ok(wave.length > 10_000, name);
    assert.ok(wave.subarray(44).some((sample) => sample !== 0), `Silent ${name}`);
  }
});
