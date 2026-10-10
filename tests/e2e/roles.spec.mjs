import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { resolve, extname } from "node:path";
import { fileURLToPath } from "node:url";
import { test, expect } from "@playwright/test";

const dist = resolve(fileURLToPath(new URL("../../frontend/dist/", import.meta.url)));

test("Arabic manager role editor uses the fixed permission catalog and versioned commands", async ({ page }) => {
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
      const content = await readFile(file);
      response.writeHead(200, { "content-type": `${type}; charset=utf-8` });
      response.end(content);
    } catch {
      if (!response.destroyed && !response.headersSent) response.writeHead(404).end();
      else if (!response.destroyed) response.destroy();
    }
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  const origin = `http://127.0.0.1:${server.address().port}`;
  let signedIn = false;
  let custom = null;
  let putIfMatch = "";
  let deleteIfMatch = "";
  try {
    await page.route("**/api/v1/**", async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      const send = (status, body) => route.fulfill({ status, contentType: "application/json",
        body: JSON.stringify(body) });
      if (path === "/api/v1/auth/csrf") return send(200,
        { headerName: "X-CSRF-TOKEN", token: "role-fixture-token" });
      if (path === "/api/v1/auth/me") return signedIn
        ? send(200, { id: "manager", username: "manager", displayName: "مدير",
          mustChangePassword: false, protectedManager: true,
          permissions: ["roles.manage", "users.manage"] })
        : send(401, { code: "UNAUTHENTICATED", message: "يرجى تسجيل الدخول.",
          fieldErrors: {}, requestId: "fixture" });
      if (path === "/api/v1/auth/login") { signedIn = true; return send(200,
        { id: "manager", username: "manager", displayName: "مدير",
          mustChangePassword: false, protectedManager: true,
          permissions: ["roles.manage", "users.manage"] }); }
      if (path === "/api/v1/admin/permissions") return send(200, [
        { key: "tasks.start", nameAr: "بدء تنفيذ المهام", descriptionAr: "", protectedScope: false },
        { key: "reports.read", nameAr: "عرض التقارير", descriptionAr: "", protectedScope: false },
        { key: "refunds.confirm", nameAr: "تأكيد الاسترداد", descriptionAr: "", protectedScope: true },
        { key: "orders.review", nameAr: "مراجعة الطلبات", descriptionAr: "", protectedScope: true },
        { key: "complaints.read", nameAr: "عرض الشكاوى", descriptionAr: "", protectedScope: true },
      ]);
      if (path === "/api/v1/admin/roles" && request.method() === "GET") return send(200, [
        { id: "manager-role", code: "SYSTEM_MANAGER", nameAr: "مدير", descriptionAr: "مدير",
          protectedRole: true, permissionKeys: ["roles.manage", "users.manage"],
          assignedUsers: 1, version: 0 }, ...(custom ? [custom] : []),
      ]);
      if (path === "/api/v1/admin/roles" && request.method() === "POST") {
        const body = request.postDataJSON();
        custom = { ...body, id: "custom-role", protectedRole: false, assignedUsers: 0, version: 0 };
        return send(201, custom);
      }
      if (path === "/api/v1/admin/roles/custom-role" && request.method() === "PUT") {
        putIfMatch = request.headers()["if-match"];
        custom = { ...custom, ...request.postDataJSON(), version: custom.version + 1 };
        return send(200, custom);
      }
      if (path === "/api/v1/admin/roles/custom-role" && request.method() === "DELETE") {
        deleteIfMatch = request.headers()["if-match"];
        custom = null;
        return route.fulfill({ status: 204, body: "" });
      }
      return send(404, { code: "NOT_FOUND", message: "غير موجود", fieldErrors: {},
        requestId: "fixture" });
    });

    await page.goto(`${origin}/admin/roles`);
    await expect(page.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    await page.getByLabel("اسم المستخدم").fill("manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("manager-test-only");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.getByRole("heading", { name: "الأدوار والصلاحيات" })).toBeVisible();
    await page.getByRole("button", { name: "إنشاء دور" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("رمز الدور الثابت").fill("CUSTOM_DESIGN");
    await dialog.getByLabel("اسم الدور بالعربية").fill("مصمم");
    await dialog.getByLabel("الوصف").fill("دور تصميم محلي");
    await dialog.getByRole("checkbox", { name: /بدء تنفيذ المهام/ }).check();
    for (const name of [/تأكيد الاسترداد/, /مراجعة الطلبات/, /عرض الشكاوى/]) {
      await expect(dialog.getByRole("checkbox", { name })).toBeEnabled();
      await dialog.getByRole("checkbox", { name }).check();
    }
    await dialog.getByRole("button", { name: "حفظ الدور" }).click();
    await expect(page.getByRole("heading", { name: "مصمم" })).toBeVisible();
    expect(custom.permissionKeys).toEqual(["tasks.start", "refunds.confirm", "orders.review", "complaints.read"]);

    await page.getByRole("article").filter({ hasText: "CUSTOM_DESIGN" })
      .getByRole("button", { name: "تعديل" }).click();
    const edit = page.getByRole("dialog");
    await edit.getByLabel("اسم الدور بالعربية").fill("مصمم أول");
    await edit.getByRole("checkbox", { name: /بدء تنفيذ المهام/ }).uncheck();
    for (const name of [/تأكيد الاسترداد/, /مراجعة الطلبات/, /عرض الشكاوى/]) {
      await edit.getByRole("checkbox", { name }).uncheck();
    }
    await edit.getByRole("checkbox", { name: /عرض التقارير/ }).check();
    await edit.getByRole("button", { name: "حفظ الدور" }).click();
    await expect(page.getByRole("heading", { name: "مصمم أول" })).toBeVisible();
    expect(putIfMatch).toBe('"0"');
    expect(custom.permissionKeys).toEqual(["reports.read"]);

    await page.getByRole("article").filter({ hasText: "CUSTOM_DESIGN" })
      .getByRole("button", { name: "تعديل" }).click();
    await page.getByRole("dialog").getByRole("checkbox", { name: /عرض التقارير/ }).uncheck();
    await page.getByRole("dialog").getByRole("button", { name: "حفظ الدور" }).click();
    expect(putIfMatch).toBe('"1"');
    expect(custom.permissionKeys).toEqual([]);

    await page.getByRole("article").filter({ hasText: "CUSTOM_DESIGN" })
      .getByRole("button", { name: "حذف" }).click();
    await expect(page.getByRole("heading", { name: "تأكيد حذف الدور" })).toBeVisible();
    await page.getByRole("button", { name: "تأكيد الحذف" }).click();
    await expect(page.getByRole("heading", { name: "مصمم أول" })).toHaveCount(0);
    expect(deleteIfMatch).toBe('"2"');
  } finally {
    await new Promise((done, reject) => server.close((error) => error ? reject(error) : done()));
  }
});
