import { request } from "@playwright/test";
import { createHash, randomUUID } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { performance } from "node:perf_hooks";

const origin = process.env.ROWAD_LOAD_ORIGIN ?? "https://127.0.0.1:55445";
if (!/^https:\/\/(127\.0\.0\.1|localhost):55445$/.test(origin)) {
  throw new Error("Load runner is restricted to the disposable loopback service");
}
const output = new URL("../evidence/performance/history-run.json", import.meta.url);
const id = (kind, n) => {
  const hex = createHash("md5").update(`rowad-load-22-04-${kind}-${n}`).digest("hex");
  return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`;
};
const actors = ["manager", "employee_1", "employee_2", "employee_3",
  "cashier_1", "cashier_2", "technician_1", "technician_2",
  "technician_3", "technician_4"];
const sessions = [];
const taskOffset = Number(process.env.ROWAD_LOAD_TASK_OFFSET ?? 0);
const cashierOrderIds = (process.env.ROWAD_LOAD_CASHIER_ORDER_IDS ?? "")
  .split(",").map(value => value.trim()).filter(Boolean);
if (!Number.isInteger(taskOffset) || taskOffset < 0 || taskOffset > 3000) {
  throw new Error("Invalid disposable task offset");
}
if (cashierOrderIds.length !== 0 && cashierOrderIds.length !== 2) {
  throw new Error("Provide exactly two disposable invoiced orders for cashier writes");
}
const samples = [];
const failures = [];
async function send(who, category, method, path, data) {
  const headers = method === "GET" ? {} : {
    "X-CSRF-TOKEN": who.csrf, "Idempotency-Key": randomUUID() };
  const start = performance.now();
  const response = await who.context.fetch(origin + path, { method, headers,
    data, timeout: 30000 });
  const elapsedMs = performance.now() - start;
  const body = response.headers()["content-type"]?.includes("json")
    ? await response.json() : await response.text();
  samples.push({ actor: who.name, category, method, path: path.split("?")[0],
    status: response.status(), elapsedMs: Math.round(elapsedMs * 10) / 10 });
  if (response.status() >= 400) failures.push({ actor: who.name, category,
    path, status: response.status(), body });
  return { status: response.status(), body };
}
function percentile(values, p) {
  if (!values.length) return null;
  const sorted = [...values].sort((a,b) => a-b);
  return Math.round(sorted[Math.ceil(p*sorted.length)-1] * 10) / 10;
}
try {
  for (const name of actors) {
    const context = await request.newContext({ ignoreHTTPSErrors: true });
    const pre = await context.get(origin + "/api/v1/auth/csrf");
    const { token } = await pre.json();
    const login = await context.post(origin + "/api/v1/auth/login", {
      headers: { "X-CSRF-TOKEN": token },
      data: { username: `load22_${name}`, password: "Rowad-Test-2026!" } });
    if (login.status() !== 200) throw new Error(`Login ${name}: ${login.status()} ${await login.text()}`);
    const refresh = await context.get(origin + "/api/v1/auth/csrf");
    sessions.push({ name, context, csrf: (await refresh.json()).token });
  }
  const beganAt = new Date().toISOString();
  const work = sessions.map(async (who, actorIndex) => {
    const role = who.name.split("_")[0];
    for (let iteration = 0; iteration < 30; iteration++) {
      const item = (iteration + actorIndex * 113) % 18_250 + 1;
      if (role === "technician") {
        if (iteration % 6 === 0) {
          const taskNumber = 4 * (taskOffset + actorIndex * 10 + iteration + 1);
          await send(who, "mutation", "POST", `/api/v1/tasks/${id("task",taskNumber)}/start`);
        } else if (iteration % 2 === 0) {
          await send(who, "list", "GET", `/api/v1/tasks?page=${iteration % 3}&size=20`);
        } else {
          await send(who, "detail", "GET", `/api/v1/tasks/${id("task",item)}`);
        }
      } else if (role === "employee") {
        const ownOrder = iteration * 3 + Number(who.name.at(-1)) + 2;
        if (iteration % 6 === 0) {
          await send(who, "mutation", "POST", "/api/v1/orders", {
            customerName: `عميل حمل متزامن ${who.name} ${iteration}`,
            customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0,
            items: [{ catalogItemId: "00000000-0000-4000-8800-000000000001",
              catalogVersion: 0, quantity: "1.000" }] });
        } else if (iteration % 2 === 0) {
          await send(who, "list", "GET", `/api/v1/orders?page=${iteration % 3}&size=20`);
        } else {
          await send(who, "detail", "GET", `/api/v1/orders/${id("order",ownOrder)}`);
        }
      } else if (role === "cashier") {
        if (iteration === 0 && cashierOrderIds.length === 2) {
          const cashierIndex=Number(who.name.at(-1))-1;
          await send(who,"mutation","POST",
            `/api/v1/orders/${cashierOrderIds[cashierIndex]}/payment`);
        } else if (iteration % 2 === 0) {
          await send(who, "list", "GET", `/api/v1/orders?page=${iteration % 3}&size=20`);
        } else {
          await send(who, "detail", "GET", `/api/v1/orders/${id("order",item)}`);
        }
      } else {
        const path = iteration % 2 === 0 ? "/api/v1/orders" : "/api/v1/tasks";
        await send(who, "list", "GET", `${path}?page=${iteration % 3}&size=20`);
      }
    }
  });
  await Promise.all(work);
  const finishedAt = new Date().toISOString();
  const categories = Object.fromEntries(["list", "detail", "mutation"].map(category => {
    const values = samples.filter(s => s.category === category && s.status < 400).map(s => s.elapsedMs);
    return [category, { count: values.length, p50Ms: percentile(values,.5),
      p95Ms: percentile(values,.95), maxMs: values.length ? Math.max(...values) : null }];
  }));
  const result = { origin, beganAt, finishedAt, actorCount: sessions.length,
    backgroundFixture: { orders: 36500, orderLines: 45625, tasks: 18250 },
    categories, failures, samples,
    targets: { listAndDetailP95Ms: 1000, mutationP95Ms: 2000 },
    pass: failures.length === 0 && categories.list.p95Ms < 1000 &&
      categories.detail.p95Ms < 1000 && categories.mutation.p95Ms < 2000 };
  await mkdir(new URL("../evidence/performance/", import.meta.url), { recursive: true });
  await writeFile(output, JSON.stringify(result, null, 2) + "\n");
  process.stdout.write(JSON.stringify({ categories, failures: failures.length, pass: result.pass }) + "\n");
  if (!result.pass) process.exitCode = 1;
} finally {
  await Promise.all(sessions.map(s => s.context.dispose()));
}
