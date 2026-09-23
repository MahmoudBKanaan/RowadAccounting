import { request } from "@playwright/test";
import { randomUUID } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { request as httpsRequest } from "node:https";
import { Readable } from "node:stream";
import { performance } from "node:perf_hooks";

const origin = "https://127.0.0.1:55445";
const sessions = [];
async function login(username) {
  const context = await request.newContext({ ignoreHTTPSErrors: true });
  const { token } = await (await context.get(origin + "/api/v1/auth/csrf")).json();
  const response = await context.post(origin + "/api/v1/auth/login", {
    headers: { "X-CSRF-TOKEN": token },
    data: { username, password: "Rowad-Test-2026!" } });
  if (response.status() !== 200) throw new Error(`Login ${username}: ${response.status()}`);
  const csrf = (await (await context.get(origin + "/api/v1/auth/csrf")).json()).token;
  const cookies = (await context.storageState()).cookies
    .map(cookie => `${cookie.name}=${cookie.value}`).join("; ");
  const result = { username, context, csrf, cookies };
  sessions.push(result);
  return result;
}
function upload(session, size, label) {
  return new Promise((resolve, reject) => {
    const boundary = `rowad-load-${randomUUID()}`;
    const prefix = Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${label}.ai"\r\nContent-Type: application/octet-stream\r\n\r\n`);
    const suffix = Buffer.from(`\r\n--${boundary}--\r\n`);
    const started = performance.now();
    const responseChunks = [];
    const req = httpsRequest(origin + "/api/v1/uploads", {
      method: "POST", rejectUnauthorized: false,
      headers: { Cookie: session.cookies, "X-CSRF-TOKEN": session.csrf,
        "Content-Type": `multipart/form-data; boundary=${boundary}`,
        "Content-Length": prefix.length + size + suffix.length } }, response => {
      response.on("data", chunk => responseChunks.push(chunk));
      response.on("end", () => resolve({ label, fileBytes: size,
        requestBytes: prefix.length + size + suffix.length,
        status: response.statusCode, elapsedMs: Math.round(performance.now()-started),
        body: Buffer.concat(responseChunks).toString("utf8").slice(0,2000) }));
    });
    req.on("error", reject);
    const body = Readable.from((async function* () {
      yield prefix;
      const chunk = Buffer.alloc(64*1024, 65);
      for (let remaining = size; remaining > 0; remaining -= chunk.length) {
        yield chunk.subarray(0, Math.min(remaining, chunk.length));
      }
      yield suffix;
    })());
    body.on("error", reject);
    body.pipe(req);
  });
}
try {
  const first = await login("load22_employee_1");
  const second = await login("load22_employee_2");
  const beganAt = new Date().toISOString();
  const pair = await Promise.all([
    upload(first, 100_000_000, "exact-a"),
    upload(second, 100_000_000, "exact-b")]);
  const extra = await upload(first, 100_000_001, "extra-byte");
  const result = { origin, beganAt, finishedAt: new Date().toISOString(),
    pair, extra, pass: pair.every(item => item.status === 201) && extra.status === 413 };
  const dir = new URL("../evidence/performance/", import.meta.url);
  await mkdir(dir, { recursive: true });
  await writeFile(new URL("upload-run.json", dir), JSON.stringify(result,null,2)+"\n");
  process.stdout.write(JSON.stringify({ pair: pair.map(x => ({status:x.status,elapsedMs:x.elapsedMs})),
    extra: { status:extra.status,elapsedMs:extra.elapsedMs }, pass:result.pass })+"\n");
  if (!result.pass) process.exitCode = 1;
} finally {
  await Promise.all(sessions.map(s => s.context.dispose()));
}
