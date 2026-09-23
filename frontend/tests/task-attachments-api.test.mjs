import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { attachmentDownloadPath, fetchAttachmentThumbnail } from
  "../src/features/tasks/attachmentsApi.ts";

const id = "11111111-2222-4333-8444-555555555555";

test("attachment URLs contain only a validated opaque file ID", () => {
  assert.equal(attachmentDownloadPath(id), `/api/v1/files/${id}/download`);
  assert.throws(() => attachmentDownloadPath("../../private-file"));
  assert.throws(() => attachmentDownloadPath("not-a-uuid"));
});

test("thumbnail fetch is same-origin, background and accepts only bounded PNG", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    return new Response(new Uint8Array([137, 80, 78, 71]), {
      status: 200, headers: { "Content-Type": "image/png" },
    });
  };
  try {
    const blob = await fetchAttachmentThumbnail(id, new AbortController().signal);
    assert.equal(blob.type, "image/png");
    assert.equal(calls.length, 1);
    assert.equal(calls[0].path, `/api/v1/files/${id}/thumbnail`);
    assert.equal(calls[0].init.credentials, "same-origin");
    assert.equal(calls[0].init.headers.get("X-Rowad-Activity"), "background");
    assert.equal(calls[0].init.headers.has("X-CSRF-TOKEN"), false);
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

test("thumbnail client refuses non-PNG inline bytes", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  globalThis.fetch = async () => new Response("<script>unsafe</script>", {
    status: 200, headers: { "Content-Type": "text/html" },
  });
  try {
    await assert.rejects(fetchAttachmentThumbnail(id, new AbortController().signal));
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});
