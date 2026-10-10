import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { pathToFileURL } from "node:url";
import { execFileSync, spawn, type ChildProcess } from "node:child_process";
import { readFileSync, realpathSync } from "node:fs";
import { resolve } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(context: BrowserContext, origin: string, username: string,
  password = "Rowad-Test-2026!") {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill(password);
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function post(page: Page, path: string, body: unknown) {
  return page.evaluate(async ({ path, body }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const response = await fetch(path, { method: "POST", headers: {
      "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID(),
      "Content-Type": "application/json",
    }, body: JSON.stringify(body) });
    return { status: response.status, body: await response.json().catch(() => null) };
  }, { path, body });
}

test("a claimed export survives an actual backend process restart with its saved input",
  async ({ browser }) => {
    test.setTimeout(300_000);
    test.skip(!process.env.ROWAD_TEST_BACKEND_PID || !process.env.ROWAD_TEST_BACKEND_JAR
      || !process.env.ROWAD_TEST_JAVA || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable restart-capable HTTPS runner");
    // Prove ownership before killing a process or changing a lease. Ports may
    // differ between isolated runners; the physical marked cluster may not.
    const database = /^jdbc:postgresql:\/\/127\.0\.0\.1:(\d+)\/rowad_test_0205$/
      .exec(process.env.ROWAD_DB_URL ?? "");
    expect(database, "restart requires the loopback test database").not.toBeNull();
    const cluster = realpathSync(process.env.ROWAD_TEST_CLUSTER_DIR!);
    expect(cluster.toLowerCase().startsWith("c:\\rowadbuildcache\\disposable\\")).toBe(true);
    const marker = process.env.ROWAD_TEST_CLUSTER_MARKER ?? "ROWAD_TEST_ONLY.marker";
    expect(["ROWAD_TEST_ONLY.marker", "ROWAD_171_TEST_ONLY.marker"]).toContain(marker);
    expect(readFileSync(resolve(cluster, marker), "utf8").trim()).toBe(
      marker === "ROWAD_171_TEST_ONLY.marker" ? "ROWAD_171_TEST_ONLY"
        : "ROWAD_DISPOSABLE_TEST_CLUSTER_0205");
    const psql = "C:\\RowadBuildTools\\postgresql-17.11\\pgsql\\bin\\psql.exe";
    const psqlArgs = ["-X", "-v", "ON_ERROR_STOP=1", "-h", "127.0.0.1", "-p",
      database![1], "-U", "rowad_migrator", "-d", "rowad_test_0205"];
    const databaseEnvironment = { ...process.env,
      PGPASSWORD: process.env.ROWAD_DB_MIGRATION_PASSWORD };
    const actualCluster = execFileSync(psql, [...psqlArgs, "-tA", "-c", "SHOW data_directory"],
      { env: databaseEnvironment, encoding: "utf8" }).trim();
    expect(realpathSync(actualCluster).toLowerCase()).toBe(cluster.toLowerCase());
    const backend = new URL(process.env.ROWAD_REAL_AUTH_ORIGIN!);
    expect(backend.protocol).toBe("https:");
    expect(backend.hostname).toBe("127.0.0.1");
    const service = await startRealServiceOrigin();
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    let replacement: ChildProcess | null = null;
    try {
      const manager = await login(context, service.origin, "e2e_manager");
      const created = await post(manager, "/api/v1/report-jobs", {
        type: "order-register", filters: { dateBasis: "creation",
          from: "2099-04-01", to: "2099-04-01" },
      });
      expect(created.status, JSON.stringify(created.body)).toBe(202);
      const id = created.body.id as string;
      expect(id).toMatch(/^[0-9a-f-]{36}$/);
      await expect.poll(async () => (await context.request.get(
        `${service.origin}/api/v1/report-jobs/${id}`)).json().then((job) => job.state),
      { timeout: 20_000 }).toBe("RUNNING");
      process.kill(Number(process.env.ROWAD_TEST_BACKEND_PID));
      await expect.poll(async () => (await context.request.get(
        `${service.origin}/api/v1/auth/csrf`)).status(),
      { timeout: 10_000 }).toBe(502);
      const updated = execFileSync(psql, [...psqlArgs, "-c", `UPDATE report_job SET lease_expires_at=`
          + `claimed_at+INTERVAL '1 microsecond' WHERE id='${id}' AND state='RUNNING'`],
      { env: databaseEnvironment,
        encoding: "utf8" });
      expect(updated).toContain("UPDATE 1");
      const args = ["-jar", process.env.ROWAD_TEST_BACKEND_JAR!,
        "--spring.profiles.active=test", `--server.port=${backend.port}`,
        "--server.address=127.0.0.1",
        "--spring.datasource.hikari.maximum-pool-size=10",
        "--management.server.port=0", "--server.ssl.enabled=true",
        `--server.ssl.key-store=${pathToFileURL(process.env.ROWAD_REAL_AUTH_PFX!).href}`,
        "--server.ssl.key-store-type=PKCS12",
        "--server.ssl.key-store-password=disposable-https-test-only",
        "--server.ssl.key-alias=rowadtest"];
      replacement = spawn(process.env.ROWAD_TEST_JAVA!, args,
        { env: process.env, windowsHide: true, stdio: "ignore" });
      await expect.poll(async () => (await context.request.get(
        `${service.origin}/api/v1/auth/csrf`)).status(),
      { timeout: 60_000 }).toBe(200);
      await expect.poll(async () => (await context.request.get(
        `${service.origin}/api/v1/report-jobs/${id}`)).json(),
      { timeout: 120_000 }).toMatchObject({ state: "READY", attempts: 2,
        asOf: created.body.asOf });
      const download = await context.request.get(
        `${service.origin}/api/v1/report-jobs/${id}/download`);
      expect(download.status()).toBe(200);
      expect((await download.body()).subarray(0, 5).toString("ascii")).toBe("%PDF-");
    } finally {
      if (replacement && !replacement.killed) replacement.kill();
      await context.close();
      await service.close();
    }
  });
