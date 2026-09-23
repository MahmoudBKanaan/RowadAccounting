import test from "node:test";
import assert from "node:assert/strict";
import { getTaskOptions, retainedFiles, taskDraft } from "../src/features/tasks/taskFiles.ts";

const staged = (id, kind = "DESIGN") => ({ localId: id, kind, name: `${id}.pdf`,
  byteSize: 100, mimeClassification: "application/pdf", state: "staged",
  progress: 100, uploadId: id });

test("task request distinguishes temporary upload IDs from saved attachment IDs", () => {
  const retained = retainedFiles([{ id: "saved", kind: "DESIGN", position: 1,
    originalName: "تصميم.pdf", byteSize: 25, mimeClassification: "application/pdf" }]);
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
