import { createHash } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { resolve, join } from "node:path";

const root = resolve(process.env.ROWAD_LOAD_UPLOAD_ROOT ??
  "C:/RowadBuildCache/disposable/22-04-load-uploads");
if (!root.toLowerCase().includes("disposable")) {
  throw new Error("Refusing a non-disposable upload root");
}
let bytes = 0;
for (let n = 1; n <= 18_250; n++) {
  const hex = createHash("md5").update(`rowad-load-22-04-storage-${n}`).digest("hex");
  const key = `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
  const dir = join(root, "final", key);
  const blob = Buffer.from(`%PDF-1.4\nRowad load design ${n}\n%%EOF\n`);
  await mkdir(dir, { recursive: true });
  await writeFile(join(dir, "blob"), blob, { flag: "wx" });
  bytes += blob.length;
}
process.stdout.write(JSON.stringify({ root, count: 18_250, bytes }) + "\n");
