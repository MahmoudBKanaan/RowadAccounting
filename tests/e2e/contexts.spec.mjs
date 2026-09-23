import { createServer } from "node:http";
import { test, expect } from "@playwright/test";
import { testRoles } from "./fixtures/roles.mjs";

test("four role-labelled browser contexts remain independent", async ({ browser }) => {
  const server = createServer((_request, response) => {
    response.writeHead(200, { "content-type": "text/html; charset=utf-8" });
    response.end("<!doctype html><html lang='ar' dir='rtl'><title>اختبار الجلسات</title></html>");
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  const origin = `http://127.0.0.1:${address.port}`;
  const contexts = [];
  try {
    for (const actor of testRoles) {
      const context = await browser.newContext();
      contexts.push(context);
      await context.addCookies([{
        name: "rowad_e2e_actor",
        value: actor.username,
        url: origin,
        sameSite: "Lax",
      }]);
      const page = await context.newPage();
      await page.goto(origin);
      await page.evaluate((username) => localStorage.setItem("actor", username), actor.username);
    }

    expect(contexts).toHaveLength(4);
    for (let index = 0; index < testRoles.length; index += 1) {
      const actor = testRoles[index];
      const page = contexts[index].pages()[0];
      await expect(page).toHaveTitle("اختبار الجلسات");
      expect(await page.evaluate(() => localStorage.getItem("actor"))).toBe(actor.username);
      expect((await contexts[index].cookies(origin)).find((cookie) =>
        cookie.name === "rowad_e2e_actor")?.value).toBe(actor.username);
      for (const other of testRoles.filter((candidate) => candidate !== actor)) {
        expect(await page.evaluate((username) =>
          localStorage.getItem("actor") === username, other.username)).toBe(false);
      }
    }
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
  }
});
