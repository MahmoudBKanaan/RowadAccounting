import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { resolve, extname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { test, expect } from "@playwright/test";

const dist = resolve(fileURLToPath(new URL("../../frontend/dist/", import.meta.url)));
const roleOne = "00000000-0000-4000-8100-000000000001";
const roleTwo = "00000000-0000-4000-8100-000000000002";

test("Arabic manager page creates a multi-role user and confirms deactivation", async ({ page }) => {
  const server = createServer(async (request, response) => {
    try {
      const path = new URL(request.url, "http://127.0.0.1").pathname;
      const file = path.startsWith("/assets/") ? resolve(dist, `.${path}`) : resolve(dist, "index.html");
      if (!file.startsWith(dist + "\\") && file !== resolve(dist, "index.html")) {
        response.writeHead(404).end(); return;
      }
      const kind = extname(file);
      const type = kind === ".js" ? "text/javascript" : kind === ".css" ? "text/css"
        : kind === ".svg" ? "image/svg+xml" : kind === ".ttf" ? "font/ttf" : "text/html";
      response.writeHead(200, { "content-type": `${type}; charset=utf-8` });
      response.end(await readFile(file));
    } catch { response.writeHead(404).end(); }
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  const origin = `http://127.0.0.1:${server.address().port}`;
  let signedIn = false;
  let maintenanceActive = false;
  let dropMe = false;
  const staff = [];
  let sawVersionHeader = false;
  let rejectNextPatch = false;
  let slowSearchSettled;
  const slowSearchDone = new Promise((resolve) => { slowSearchSettled = resolve; });
  try {
    await page.route("**/api/v1/**", async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      const send = (status, body) => route.fulfill({ status, contentType: "application/json",
        body: JSON.stringify(body) });
      if (path === "/api/v1/auth/csrf") return send(200,
        { headerName: "X-CSRF-TOKEN", token: "browser-fixture-token" });
      if (path === "/api/v1/auth/me" && dropMe) return route.abort("failed");
      if (path === "/api/v1/auth/me") return signedIn
        ? send(200, { id: "manager", username: "manager", displayName: "مدير",
          mustChangePassword: false, protectedManager: true,
          permissions: ["users.manage", "roles.manage"], maintenanceActive })
        : send(401, { code: "UNAUTHENTICATED", message: "يرجى تسجيل الدخول.",
          fieldErrors: {}, requestId: "fixture" });
      if (path === "/api/v1/auth/login") { signedIn = true; return send(200,
        { id: "manager", username: "manager", displayName: "مدير",
          mustChangePassword: false, protectedManager: true,
          permissions: ["users.manage", "roles.manage"], maintenanceActive }); }
      if (path === "/api/v1/admin/roles") return send(200, [
        { id: roleOne, code: "EMPLOYEE", nameAr: "موظف", protectedRole: false },
        { id: roleTwo, code: "CASHIER", nameAr: "كاشير", protectedRole: false },
      ]);
      if (path === "/api/v1/admin/users" && request.method() === "GET") {
        const query = new URL(request.url()).searchParams;
        const pageNumber = Number(query.get("page") ?? "0");
        const size = Number(query.get("size") ?? "25");
        const search = query.get("search") ?? "";
        if (search === "conflict") return send(409, { code: "STALE_LIST",
          message: "تغيرت البيانات. حدّث القائمة.", fieldErrors: {}, requestId: "fixture" });
        if (search === "error") return send(503, { code: "TEMPORARY_UNAVAILABLE",
          message: "الخدمة غير متاحة مؤقتاً.", fieldErrors: {}, requestId: "fixture" });
        let matching = search === "slow"
          ? [{ ...staff[0], id: "old-result", username: "slow", displayName: "نتيجة قديمة" }]
          : staff.filter((user) => `${user.username} ${user.displayName}`.includes(search));
        const result = { items: matching.slice(pageNumber * size, (pageNumber + 1) * size),
          page: pageNumber, size, totalElements: matching.length };
        if (search === "slow") {
          await new Promise((resolve) => setTimeout(resolve, 900));
          try { return await send(200, result); }
          catch { return; }
          finally { slowSearchSettled(); }
        }
        return send(200, result);
      }
      if (path === "/api/v1/admin/users" && request.method() === "POST") {
        const body = request.postDataJSON();
        staff.push({ id: "11111111-1111-4111-8111-111111111111", username: body.username,
          displayName: body.displayName, active: true, mustChangePassword: true,
          roleIds: body.roleIds, version: 1, createdAt: new Date().toISOString(),
          updatedAt: new Date().toISOString() });
        return send(201, { user: staff[0], temporaryPassword: "fixture-temporary-only",
          expiresAt: new Date(Date.now() + 3600000).toISOString() });
      }
      if (path.startsWith("/api/v1/admin/users/") && request.method() === "PATCH") {
        if (rejectNextPatch) {
          rejectNextPatch = false;
          return send(409, { code: "VERSION_CONFLICT", message: "تغير السجل؛ حدّث البيانات.",
            fieldErrors: {}, requestId: "fixture" });
        }
        sawVersionHeader = request.headers()["if-match"] === '"1"';
        const body = request.postDataJSON();
        staff[0] = { ...staff[0], ...body, version: 2, updatedAt: new Date().toISOString() };
        return send(200, { user: staff[0], temporaryPassword: null, expiresAt: null });
      }
      if (path.startsWith("/api/v1/admin/users/") && request.method() === "DELETE") {
        staff[0] = { ...staff[0], active: false, version: 3 };
        return route.fulfill({ status: 204, body: "" });
      }
      return send(404, { code: "NOT_FOUND", message: "غير موجود", fieldErrors: {},
        requestId: "fixture" });
    });

    await page.goto(`${origin}/admin/users`);
    await expect(page.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    await page.getByLabel("اسم المستخدم").fill("manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("manager-test-only");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.getByRole("heading", { name: "المستخدمون" })).toBeVisible();
    await page.getByRole("button", { name: "إضافة مستخدم" }).click();
    const editor = page.getByRole("dialog");
    await editor.getByLabel("موظف").check();
    await editor.getByLabel("كاشير").check();
    await editor.getByRole("button", { name: "إنشاء الحساب" }).click();
    await expect(editor.getByText("اسم المستخدم يجب ألا يقل عن ٣ أحرف")).toBeVisible();
    await editor.getByLabel("اسم المستخدم").fill("staff123");
    await editor.getByLabel("اسم العرض بالعربية").fill("أحمد Test 42");
    await editor.getByRole("button", { name: "إنشاء الحساب" }).click();
    await expect(page.getByRole("heading", { name: "كلمة مرور مؤقتة لمرة واحدة" })).toBeVisible();
    expect(staff[0].displayName).toBe("أحمد Test 42");
    expect(staff[0].roleIds).toEqual([roleOne, roleTwo]);
    await expect(page.getByRole("dialog").locator("bdi[dir=ltr]").filter({ hasText: "staff123" }))
      .toHaveText("staff123");
    await page.getByRole("button", { name: "فهمت، إغلاق" }).click();
    await expect(page.getByText("أحمد Test 42")).toBeVisible();
    await expect(page.locator(".users-table .users-date[dir=ltr]"))
      .toContainText(/^[0-9]{4}\/[0-9]{2}\/[0-9]{2} [0-9]{2}:[0-9]{2}$/);

    await page.getByRole("button", { name: "تعديل" }).click();
    await page.getByRole("dialog").getByLabel("كاشير").uncheck();
    await page.getByRole("button", { name: "حفظ التعديلات" }).click();
    await expect(page.getByText("حُفظت بيانات المستخدم.")).toBeVisible();
    expect(sawVersionHeader).toBe(true);
    expect(staff[0].roleIds).toEqual([roleOne]);

    rejectNextPatch = true;
    await page.getByRole("button", { name: "تعديل" }).click();
    await page.getByRole("dialog").getByRole("button", { name: "حفظ التعديلات" }).click();
    await expect(page.getByRole("dialog").getByText("تغيرت البيانات", { exact: true }))
      .toBeVisible();
    await expect(page.getByRole("dialog").getByRole("button", { name: "حفظ التعديلات" }))
      .toBeDisabled();
    await page.getByRole("dialog").getByRole("button", { name: "تحديث البيانات" }).click();
    await expect(page.getByRole("dialog")).toHaveCount(0);

    await page.getByRole("button", { name: "تعطيل أو حذف" }).click();
    await expect(page.getByRole("heading", { name: "تأكيد تعطيل أو حذف الحساب" })).toBeVisible();
    await page.getByRole("button", { name: "تأكيد العملية" }).click();
    await expect(page.getByText("معطل", { exact: true })).toBeVisible();
    await expect(page.locator(".status-badge").first().locator("svg[aria-hidden=true]"))
      .toHaveCount(1);

    const timestamp = new Date().toISOString();
    for (let index = 0; index < 30; index++) staff.push({
      id: `extra-${index}`, username: `user${String(index).padStart(2, "0")}`,
      displayName: `موظف رقم ${index}`, active: true, mustChangePassword: false,
      roleIds: [roleOne], version: 1, createdAt: timestamp, updatedAt: timestamp,
    });
    await page.reload();
    await expect(page.locator(".users-table tbody tr")).toHaveCount(25);
    await page.setViewportSize({ width: 1024, height: 768 });
    const laptop = await page.evaluate(() => ({
      bodyWidth: document.documentElement.scrollWidth,
      tableTabIndex: document.querySelector(".paginated-table__scroll")?.tabIndex,
    }));
    expect(laptop.bodyWidth).toBeLessThanOrEqual(1024);
    expect(laptop.tableTabIndex).toBe(0);
    if (process.env.ROWAD_TEST_EVIDENCE_DIR) {
      await page.screenshot({ path: join(process.env.ROWAD_TEST_EVIDENCE_DIR,
        "browser-artifacts", "06.03-users-list-laptop.png"), fullPage: true });
    }
    const pager = page.getByRole("navigation", { name: "ترقيم صفحات القائمة" });
    await expect(pager).toContainText("إجمالي النتائج: 31");
    await pager.getByRole("button", { name: "التالي" }).focus();
    await page.keyboard.press("Enter");
    await expect(page).toHaveURL(/page=1/);
    await expect(page.locator(".users-table tbody tr")).toHaveCount(6);
    await expect(page.locator(".paginated-table__scroll")).toBeFocused();
    await pager.getByLabel("عدد الصفوف في الصفحة").selectOption("50");
    await expect(page).toHaveURL(/size=50/);
    await expect(page.locator(".users-table tbody tr")).toHaveCount(31);

    const searchField = page.getByRole("search").getByRole("searchbox");
    await searchField.fill("none");
    await expect(page).toHaveURL(/search=none/);
    await expect(page.getByText("لا يوجد مستخدمون مطابقون.")).toBeVisible();
    await searchField.fill("conflict");
    await expect(page.getByText("تغيرت البيانات أثناء العرض")).toBeVisible();
    await expect(page.getByRole("button", { name: "تحديث القائمة" })).toBeVisible();

    const slowRequest = page.waitForRequest((item) =>
      item.url().includes("/api/v1/admin/users?") &&
      new URL(item.url()).searchParams.get("search") === "slow");
    await searchField.fill("slow");
    await slowRequest;
    await searchField.fill("user2");
    await expect(page).toHaveURL(/search=user2/);
    await expect(page.locator(".users-table tbody tr")).toHaveCount(10);
    await slowSearchDone;
    await expect(page.locator(".users-table tbody tr")).toHaveCount(10);
    await expect(page.getByText("نتيجة قديمة")).toHaveCount(0);

    await page.goto(`${origin}/account`);
    await page.goBack();
    await expect(page).toHaveURL(/search=user2/);
    await expect(page.getByRole("search").getByRole("searchbox")).toHaveValue("user2");
    await expect(page.locator(".users-table tbody tr")).toHaveCount(10);

    await page.getByRole("button", { name: "تعديل" }).first().click();
    const draft = page.getByRole("dialog").getByLabel("اسم العرض بالعربية");
    await draft.fill("نص غير محفوظ أثناء الصيانة");
    maintenanceActive = true;
    await page.evaluate(() => window.dispatchEvent(new Event("focus")));
    await expect(page.getByRole("dialog").getByText("النظام في وضع الصيانة: القراءة متاحة", { exact: false }))
      .toBeVisible();
    await expect(page.getByRole("dialog").getByRole("button", { name: "حفظ التعديلات" }))
      .toBeDisabled();
    await expect(draft).toHaveValue("نص غير محفوظ أثناء الصيانة");

    dropMe = true;
    await page.evaluate(() => window.dispatchEvent(new Event("focus")));
    await expect(page.getByRole("dialog").getByText("انقطع الاتصال بالخادم المحلي", { exact: false }))
      .toBeVisible();
    await expect(draft).toHaveValue("نص غير محفوظ أثناء الصيانة");
    dropMe = false; maintenanceActive = false;
    await page.getByRole("dialog").getByRole("button", { name: "فحص الاتصال" }).click();
    await expect(page.getByRole("dialog").getByRole("button", { name: "حفظ التعديلات" }))
      .toBeEnabled();
  } finally {
    await new Promise((done, reject) => server.close((error) => error ? reject(error) : done()));
  }
});
