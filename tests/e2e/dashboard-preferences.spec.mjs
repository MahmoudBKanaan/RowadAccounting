import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { resolve, extname } from "node:path";
import { fileURLToPath } from "node:url";
import { test, expect } from "@playwright/test";

const dist = resolve(fileURLToPath(new URL("../../frontend/dist/", import.meta.url)));
const names = ["إجمالي الطلبات", "الطلبات بانتظار السداد", "الطلبات المدفوعة",
  "الطلبات المستردة", "طلبات هذا الشهر", "عدد المبيعات هذا الشهر",
  "قيمة المبيعات هذا الشهر", "إجمالي المهام", "المهام الجديدة",
  "المهام قيد التنفيذ", "المهام المكتملة", "المهام الفاشلة",
  "المهام المستحقة اليوم", "المهام المتأخرة", "المهام المكتملة هذا الشهر"];
const keys = ["ORDERS_TOTAL", "ORDERS_PENDING", "ORDERS_PAID", "ORDERS_REFUNDED",
  "ORDERS_THIS_MONTH", "SALES_THIS_MONTH_COUNT", "SALES_THIS_MONTH_AMOUNT",
  "TASKS_TOTAL", "TASKS_CREATED", "TASKS_IN_PROGRESS", "TASKS_COMPLETED",
  "TASKS_FAILED", "TASKS_DUE_TODAY", "TASKS_OVERDUE", "TASKS_COMPLETED_THIS_MONTH"];

test("home shows six scoped metrics and account choice persists through reload", async ({ page }) => {
  const server = createServer(async (request, response) => {
    try {
      const path = new URL(request.url, "http://127.0.0.1").pathname;
      const file = path.startsWith("/assets/") ? resolve(dist, `.${path}`) : resolve(dist, "index.html");
      if (!file.startsWith(dist + "\\") && file !== resolve(dist, "index.html")) {
        response.writeHead(404).end(); return;
      }
      const type = extname(file) === ".js" ? "text/javascript" : extname(file) === ".css"
        ? "text/css" : "text/html";
      response.writeHead(200, { "content-type": `${type}; charset=utf-8` });
      response.end(await readFile(file));
    } catch { response.writeHead(404).end(); }
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  const origin = `http://127.0.0.1:${server.address().port}`;
  let signedIn = false;
  let version = 0;
  let selectedKeys = [keys[0], keys[1], keys[7], keys[10], keys[5], keys[6]];
  let savedRequest;
  const me = { id: "employee", username: "employee", displayName: "موظف",
    mustChangePassword: false, protectedManager: false,
    permissions: ["orders.read.own", "tasks.read.own"] };
  const send = (route, status, body) => route.fulfill({ status, contentType: "application/json",
    body: JSON.stringify(body) });
  try {
    await page.route("**/api/v1/**", async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (path === "/api/v1/auth/csrf") return send(route, 200,
        { headerName: "X-CSRF-TOKEN", token: "dashboard-test-token" });
      if (path === "/api/v1/auth/me") return signedIn ? send(route, 200, me)
        : send(route, 401, { code: "UNAUTHENTICATED", message: "يرجى تسجيل الدخول.",
          fieldErrors: {}, requestId: "fixture" });
      if (path === "/api/v1/auth/login") { signedIn = true; return send(route, 200, me); }
      if (path === "/api/v1/dashboard") return send(route, 200, {
        availableMetrics: keys.map((key, index) => ({ key, label: names[index],
          description: `وصف ${names[index]}`, unit: key === "SALES_THIS_MONTH_AMOUNT" ? "SAR" : "COUNT",
          scope: "OWN", value: key === "SALES_THIS_MONTH_AMOUNT" ? "115.00" : "2" })),
        selectedKeys, preferencesVersion: version,
      });
      if (path === "/api/v1/dashboard/preferences" && request.method() === "PUT") {
        savedRequest = { headers: request.headers(), body: request.postDataJSON() };
        selectedKeys = savedRequest.body.metricKeys;
        version += 1;
        return send(route, 200, { availableMetrics: keys.map((key, index) => ({
          key, label: names[index], description: `وصف ${names[index]}`,
          unit: key === "SALES_THIS_MONTH_AMOUNT" ? "SAR" : "COUNT", scope: "OWN",
          value: key === "SALES_THIS_MONTH_AMOUNT" ? "115.00" : "2" })),
        selectedKeys, preferencesVersion: version });
      }
      return send(route, 404, { code: "NOT_FOUND", message: "غير موجود",
        fieldErrors: {}, requestId: "fixture" });
    });
    await page.goto(origin);
    await page.getByLabel("اسم المستخدم").fill("employee");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("dashboard-test-only");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.getByRole("heading", { name: "بيانات العمل" })).toBeVisible();
    await expect(page.locator(".dashboard-metric")).toHaveCount(6);
    await expect(page.locator(".dashboard-metric").first()).toContainText("بياناتك فقط");
    await expect(page.locator(".dashboard-metric").filter({ hasText: "قيمة المبيعات هذا الشهر" }))
      .toContainText("115.00 ر.س");
    await page.getByRole("link", { name: "اختيار المؤشرات" }).click();
    await expect(page.locator(".dashboard-preferences__choice")).toHaveCount(15);
    await page.getByRole("checkbox", { name: /الطلبات بانتظار السداد/ }).uncheck();
    await page.getByRole("checkbox", { name: /المهام المتأخرة/ }).check();
    await page.getByRole("button", { name: "حفظ المؤشرات" }).click();
    await expect(page.getByText("حُفظت مؤشرات الصفحة الرئيسية.")).toBeVisible();
    expect(savedRequest.headers["if-match"]).toBe('"0"');
    expect(savedRequest.body.metricKeys).toHaveLength(6);
    await page.goto(origin);
    await expect(page.locator(".dashboard-metric")).toHaveCount(6);
    await expect(page.locator(".dashboard-metric").filter({ hasText: "المهام المتأخرة" })).toBeVisible();
    await expect(page.locator(".dashboard-metric").filter({ hasText: "الطلبات بانتظار السداد" }))
      .toHaveCount(0);
  } finally {
    await new Promise((done) => server.close(done));
  }
});
