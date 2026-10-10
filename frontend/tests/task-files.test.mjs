import test from "node:test";
import assert from "node:assert/strict";
import { getTaskOptions, MAX_TASK_FILE_BYTES, retainedFiles, stageTaskFile,
  taskDraft } from "../src/features/tasks/taskFiles.ts";

const staged = (id, kind = "DESIGN") => ({ localId: id, kind, name: `${id}.pdf`,
  byteSize: 100, mimeClassification: "application/pdf", state: "staged",
  progress: 100, uploadId: id });

test("expired retained files require a replacement before saving a task", () => {
  const files = retainedFiles([{ id: "expired", kind: "DESIGN", downloadName: "design.pdf",
    byteSize: 100, mimeClassification: "application/pdf", orderLineId: null,
    expiresAt: "2026-10-01T00:00:00Z", expired: true }]);
  assert.equal(files[0].expired, true);
  assert.throws(() => taskDraft("مهمة", "", "", [], files), /٢٥ يوماً/);
  assert.doesNotThrow(() => taskDraft("مهمة", "", "", [], [staged("replacement")]));
});

test("task upload rejects files over the 20 MB byte limit before sending", () => {
  assert.equal(MAX_TASK_FILE_BYTES, 20_000_000);
  assert.throws(() => stageTaskFile({ size: 20_000_001 }, () => {},
    new AbortController().signal), /٢٠٬٠٠٠٬٠٠٠ بايت/);
});

test("task request distinguishes temporary upload IDs from saved attachment IDs", () => {
  const retained = retainedFiles([{ id: "saved", kind: "DESIGN", position: 1,
    originalName: "تصميم.pdf", downloadName: "لوحة-25-50.pdf",
    byteSize: 25, mimeClassification: "application/pdf" }]);
  assert.equal(retained[0].name, "لوحة-25-50.pdf");
  const draft = taskDraft("مهمة", "", "", [], [...retained, staged("new", "MOCKUP")]);
  assert.deepEqual(draft.attachments, [
    { retainedFileId: "saved", kind: "DESIGN", position: 1 },
    { uploadId: "new", kind: "MOCKUP", position: 2 },
  ]);
  assert.equal(draft.description, null);
});

test("task cannot claim uploading or failed file as saved production attachment", () => {
  assert.throws(() => taskDraft("مهمة", "", "", [],
    [{ ...staged("pending"), state: "uploading" }]), /انتظر اكتمال الرفع/);
  assert.throws(() => taskDraft("مهمة", "", "", [], [staged("mock", "MOCKUP")]),
    /ملف تصميم واحداً/);
  assert.throws(() => taskDraft("مهمة", "", "", [], Array.from({ length: 11 },
    (_, index) => staged(String(index)))), /عشرة مرفقات/);
});

test("new task requires unique saved order lines and sends only their IDs", () => {
  assert.throws(() => taskDraft("مهمة", "", "", [], [staged("design")],
    null, [], true), /اختر طلباً وبنداً/);
  assert.throws(() => taskDraft("مهمة", "", "", [], [staged("design")],
    "order", ["line-x", "line-x"], true), /غير مكررة/);
  assert.throws(() => taskDraft("مهمة", "", "", [], [staged("design")],
    "order", ["line-x"], true), /مهلة التسليم/);
  for (const invalid of ["0", "1.5", "8761", "oops"]) {
    assert.throws(() => taskDraft("مهمة", "", "", [], [staged("design")],
      "order", ["line-x"], true, invalid), /مهلة التسليم/);
  }
  const draft = taskDraft("مهمة", "", "", [], [staged("design")],
    "order", ["line-x", "line-f"], true, "12");
  assert.equal(draft.orderId, "order");
  assert.deepEqual(draft.orderLineIds, ["line-x", "line-f"]);
  assert.equal(draft.deliveryHours, 12);
  assert.equal(Object.hasOwn(draft, "quantity"), false);
  assert.equal(Object.hasOwn(draft, "grossAmount"), false);
});

test("task draft keeps each file and option with its selected order item", () => {
  const draft = taskDraft("مهمة", "", "", [], [
    { ...staged("design"), orderLineId: "line-a" },
    { ...staged("mock", "MOCKUP"), orderLineId: "line-b" },
  ], "order", ["line-a", "line-b"], true, "24", [
    { orderLineId: "line-a", optionCodes: ["FOREX"] },
    { orderLineId: "line-b", optionCodes: ["METAL_BOARD"] },
  ]);
  assert.deepEqual(draft.attachments.map(({ orderLineId }) => orderLineId),
    ["line-a", "line-b"]);
  assert.deepEqual(draft.lineOptions, [
    { orderLineId: "line-a", optionCodes: ["FOREX"] },
    { orderLineId: "line-b", optionCodes: ["METAL_BOARD"] },
  ]);
  assert.throws(() => taskDraft("مهمة", "", "", [],
    [{ ...staged("design"), orderLineId: "foreign" }], "order", ["line-a"], true, "24"),
  /بند غير محدد/);
});

test("task option choices load from the authenticated local API and remain codes in drafts", async () => {
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    return Response.json([{ code: "FOREX", label: "تطبيق على فوركس" }]);
  };
  try {
    const signal = new AbortController().signal;
    const choices = await getTaskOptions(signal);
    assert.deepEqual(choices, [{ code: "FOREX", label: "تطبيق على فوركس" }]);
    assert.equal(calls[0].path, "/api/v1/tasks/options");
    assert.equal(calls[0].init.signal, signal);
    assert.deepEqual(taskDraft("مهمة", "", "", [choices[0].code], [staged("design")])
      .applicationOptions, ["FOREX"]);
  } finally { globalThis.fetch = original; }
});
