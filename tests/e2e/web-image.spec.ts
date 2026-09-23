import { expect, test } from "@playwright/test";

test("production web image serves Arabic SPA and separate API/SSE over local HTTPS", async ({ browser }) => {
  const origin = process.env.ROWAD_WEB_IMAGE_ORIGIN;
  test.skip(!origin, "Requires a disposable web container and upstream fixture");
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await page.goto(`${origin}/orders/example`);
    await expect(page.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    expect(await page.locator("html").getAttribute("dir")).toBe("rtl");
    const api = await page.evaluate(async () => {
      const response = await fetch("/api/v1/auth/csrf");
      return { status: response.status, body: await response.json() };
    });
    expect(api.status).toBe(200);
    expect(api.body.path).toBe("/api/v1/auth/csrf");
    expect(api.body.forwardedProto).toBe("https");
    const event = await page.evaluate(() => new Promise<string>((resolve, reject) => {
      const stream = new EventSource("/api/v1/events");
      const timeout = setTimeout(() => { stream.close(); reject(new Error("SSE timeout")); }, 5000);
      stream.addEventListener("ready", (message) => {
        clearTimeout(timeout); stream.close(); resolve((message as MessageEvent).data);
      });
      stream.onerror = () => { clearTimeout(timeout); stream.close(); reject(new Error("SSE failed")); };
    }));
    expect(event).toContain("highWater");
    for (const path of ["/internal/maintenance", "/actuator/health/readiness",
      "/api/v1/maintenance", "/api/v1/diagnostics/health", "/api/unversioned"]) {
      expect((await page.request.get(`${origin}${path}`, { ignoreHTTPSErrors: true })).status()).toBe(404);
    }
  } finally {
    await context.close();
  }
});
