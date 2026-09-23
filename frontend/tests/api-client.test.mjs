import assert from "node:assert/strict";
import test from "node:test";
import { apiRequest, apiUpload, clearSessionClientState, setUnauthorizedHandler } from "../src/shared/api/client.ts";
import { reportIdentityAvailability } from "../src/shared/api/connection.ts";

test("XHR staging reports byte progress with same-origin CSRF and no manual multipart header", async () => {
  clearSessionClientState();
  reportIdentityAvailability(false);
  const originalFetch = globalThis.fetch;
  const originalXHR = globalThis.XMLHttpRequest;
  const sent = [];
  globalThis.fetch = async () => Response.json({ headerName: "X-CSRF-TOKEN", token: "upload-token" });
  globalThis.XMLHttpRequest = class {
    upload = {};
    headers = new Map();
    open(method, path) { this.method = method; this.path = path; }
    setRequestHeader(name, value) { this.headers.set(name, value); }
    send(body) {
      sent.push({ xhr: this, body });
      this.upload.onprogress({ lengthComputable: true, loaded: 4, total: 8 });
      this.status = 201;
      this.responseText = JSON.stringify({ uploadId: "opaque", status: "STAGED" });
      queueMicrotask(() => this.onload());
    }
  };
  try {
    const progress = [];
    const result = await apiUpload("/api/v1/uploads", new File(["design"], "تصميم.pdf"),
      (loaded, total) => progress.push([loaded, total]), new AbortController().signal);
    assert.equal(result.status, "STAGED");
    assert.deepEqual(progress, [[4, 8]]);
    assert.equal(sent[0].xhr.path, "/api/v1/uploads");
    assert.equal(sent[0].xhr.method, "POST");
    assert.equal(sent[0].xhr.withCredentials, true);
    assert.equal(sent[0].xhr.headers.get("X-CSRF-TOKEN"), "upload-token");
    assert.equal(sent[0].xhr.headers.get("Content-Type"), undefined);
    assert.equal(sent[0].body.get("file").name, "تصميم.pdf");
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.XMLHttpRequest = originalXHR;
    clearSessionClientState();
  }
});

test("same-origin multipart mutation fetches in-memory CSRF and marks background activity", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") {
      return Response.json({ headerName: "X-CSRF-TOKEN", token: "test-token" });
    }
    return Response.json({ id: "one" });
  };
  try {
    const upload = new FormData();
    upload.set("file", new Blob(["test"]), "design.txt");
    assert.deepEqual(await apiRequest("/api/v1/uploads", {
      method: "POST", body: upload, activity: "background",
    }), { id: "one" });
    assert.equal(calls.length, 2);
    assert.equal(calls[0].init.credentials, "same-origin");
    assert.equal(calls[1].init.credentials, "same-origin");
    assert.equal(calls[1].init.headers.get("X-CSRF-TOKEN"), "test-token");
    assert.equal(calls[1].init.headers.get("X-Rowad-Activity"), "background");
    assert.equal(calls[1].init.headers.has("Content-Type"), false);
  } finally {
    globalThis.fetch = original;
    clearSessionClientState();
  }
});

test("CSRF rejection refreshes once before retrying a mutation", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const tokens = [];
  let csrfReads = 0;
  globalThis.fetch = async (path, init) => {
    if (path === "/api/v1/auth/csrf") {
      csrfReads++;
      return Response.json({ headerName: "X-CSRF-TOKEN", token: `token-${csrfReads}` });
    }
    tokens.push(init.headers.get("X-CSRF-TOKEN"));
    if (tokens.length === 1) return Response.json({
      code: "CSRF_INVALID", message: "رمز غير صالح", fieldErrors: {}, requestId: "test",
    }, { status: 403 });
    return new Response(null, { status: 204 });
  };
  try {
    await apiRequest("/api/v1/auth/logout", { method: "POST" });
    assert.deepEqual(tokens, ["token-1", "token-2"]);
    assert.equal(csrfReads, 2);
    await assert.rejects(apiRequest("https://outside.example/api/v1/auth/me"));
  } finally {
    globalThis.fetch = original;
    clearSessionClientState();
  }
});

test("a stale unauthorized response cannot clear a newer session", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const error = () => Response.json({ code: "UNAUTHENTICATED", message: "يرجى تسجيل الدخول.",
    fieldErrors: {}, requestId: "test" }, { status: 401 });
  let release;
  let unauthorized = 0;
  setUnauthorizedHandler(() => { unauthorized++; });
  globalThis.fetch = () => new Promise((resolve) => { release = resolve; });
  try {
    const stale = apiRequest("/api/v1/auth/me");
    await new Promise((resolve) => setImmediate(resolve));
    clearSessionClientState(); // login/logout boundary while older request is in flight
    release(error());
    await assert.rejects(stale);
    assert.equal(unauthorized, 0);
    globalThis.fetch = async () => error();
    await assert.rejects(apiRequest("/api/v1/auth/me"));
    assert.equal(unauthorized, 1);
  } finally {
    globalThis.fetch = original;
    setUnauthorizedHandler(null);
    clearSessionClientState();
  }
});
