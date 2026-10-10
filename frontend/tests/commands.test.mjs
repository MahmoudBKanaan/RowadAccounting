import assert from "node:assert/strict";
import test from "node:test";
import { CommandIntent, clearCommandIntents, finishCommand, prepareCommand,
  versionHeader, findCommand, unresolvedCommands, discardUnsubmittedCommand, preparePaymentCommand } from "../src/shared/api/commands.ts";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { connectionState, reportIdentityAvailability, reportNetworkFailure,
  reportApiResponse } from "../src/shared/api/connection.ts";

const errorBody = (code, message) => ({ code, message, fieldErrors: {}, requestId: "test" });

test("lost response is uncertain and an explicit same-key replay resolves one server effect", async () => {
  clearSessionClientState(); clearCommandIntents(); reportIdentityAvailability(false);
  const original = globalThis.fetch;
  const received = [];
  const committed = new Map();
  let loseFirstResponse = true;
  globalThis.fetch = async (path, init) => {
    if (path === "/api/v1/auth/csrf") {
      return Response.json({ headerName: "X-CSRF-TOKEN", token: "csrf" });
    }
    const key = init.headers.get("Idempotency-Key");
    received.push({ key, body: init.body, version: init.headers.get("If-Match") });
    if (!committed.has(key)) committed.set(key, { orderNumber: "00000000" });
    if (loseFirstResponse) {
      loseFirstResponse = false;
      throw new TypeError("response lost after commit");
    }
    return Response.json(committed.get(key));
  };
  try {
    const spec = { path: "/api/v1/orders", method: "POST", operation: "orders.create",
      body: { buyerName: "أحمد", lines: [{ quantity: "1.000" }] } };
    const intent = prepareCommand("new-order-draft", spec);
    const key = intent.key;
    assert.equal((await intent.submit()).kind, "uncertain");
    assert.equal(connectionState(), "offline");
    assert.strictEqual(prepareCommand("new-order-draft", spec), intent);
    assert.throws(() => prepareCommand("new-order-draft", { ...spec, body: { buyerName: "غيره" } }));
    assert.equal((await intent.submit()).kind, "uncertain");
    assert.equal(received.length, 1, "second click must not submit again");
    assert.equal((await intent.reconcile()).kind, "uncertain", "offline must not replay");
    reportIdentityAvailability(false); // successful authenticated read after reconnection
    const resolved = await intent.reconcile();
    assert.equal(resolved.kind, "confirmed");
    assert.deepEqual(resolved.result, { orderNumber: "00000000" });
    assert.equal(committed.size, 1);
    assert.deepEqual(received.map((request) => request.key), [key, key]);
    assert.equal(received[0].body, received[1].body);
    finishCommand("new-order-draft");
  } finally {
    globalThis.fetch = original;
    clearSessionClientState(); clearCommandIntents();
  }
});

test("unavailable before dispatch stays unsubmitted and maintenance is read-only", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  let calls = 0;
  globalThis.fetch = async () => { calls++; throw new Error("unexpected fetch"); };
  try {
    reportNetworkFailure();
    const intent = new CommandIntent({ path: "/api/v1/tasks", method: "POST",
      operation: "tasks.create", body: { title: "عمل" } });
    assert.equal((await intent.submit()).kind, "unsubmitted");
    assert.equal(calls, 0);
    reportApiResponse(503, "LOCAL_MAINTENANCE");
    assert.equal(connectionState(), "maintenance");
    assert.equal((await intent.submit()).kind, "unsubmitted");
    assert.equal(calls, 0);
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

test("server dependency failure is distinct from a lost local-server connection", () => {
  clearSessionClientState(); reportIdentityAvailability(false);
  reportApiResponse(503, "STORAGE_RESERVE");
  assert.equal(connectionState(), "degraded");
  reportNetworkFailure();
  assert.equal(connectionState(), "offline");
  reportIdentityAvailability(false);
  assert.equal(connectionState(), "online");
  clearSessionClientState();
});

test("versioned commands keep quoted versions and a 409 requires refresh", async () => {
  clearSessionClientState(); reportIdentityAvailability(false);
  assert.equal(versionHeader("9223372036854775807"), '"9223372036854775807"');
  assert.throws(() => versionHeader("9223372036854775808"));
  assert.throws(() => versionHeader(Number.MAX_SAFE_INTEGER + 1));
  const original = globalThis.fetch;
  let seenVersion;
  globalThis.fetch = async (path, init) => {
    if (path === "/api/v1/auth/csrf") {
      return Response.json({ headerName: "X-CSRF-TOKEN", token: "csrf" });
    }
    seenVersion = init.headers.get("If-Match");
    return Response.json(errorBody("STALE_VERSION", "تغيّر السجل."), { status: 409 });
  };
  try {
    const intent = new CommandIntent({ path: "/api/v1/tasks/one", method: "PATCH",
      operation: "tasks.start", version: "12", body: { title: "جديد" } });
    assert.equal((await intent.submit()).kind, "conflict");
    assert.equal(seenVersion, '"12"');
    assert.equal((await intent.reconcile()).kind, "conflict");
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

test("a server maintenance rejection does not claim a confirmed write", async () => {
  clearSessionClientState(); reportIdentityAvailability(false);
  const original = globalThis.fetch;
  globalThis.fetch = async (path) => path === "/api/v1/auth/csrf"
    ? Response.json({ headerName: "X-CSRF-TOKEN", token: "csrf" })
    : Response.json(errorBody("LOCAL_MAINTENANCE", "صيانة محلية"), { status: 503 });
  try {
    const intent = new CommandIntent({ path: "/api/v1/orders", method: "POST",
      operation: "orders.create", body: {} });
    assert.equal((await intent.submit()).kind, "unsubmitted");
    assert.equal(connectionState(), "maintenance");
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

test("payment intent survives remount and authoritative balance changes with the original body and key", async () => {
  clearSessionClientState(); clearCommandIntents(); reportIdentityAvailability(false);
  const original = globalThis.fetch; const seen = []; let lose = true;
  globalThis.fetch = async (path, init) => {
    if (path === "/api/v1/auth/csrf") return Response.json({ headerName: "X-CSRF-TOKEN", token: "csrf" });
    seen.push({ key: init.headers.get("Idempotency-Key"), body: init.body });
    if (lose) { lose = false; throw new TypeError("committed response lost"); }
    return Response.json({ orderId: "one", totalPaid: "5.00", remainingBalance: "110.00" });
  };
  try {
    const id = "payment:one", intent = prepareCommand(id, { path: "/api/v1/orders/one/payment",
      method: "POST", operation: "payments.confirm", body: { amount: "5.00" } });
    assert.equal((await intent.submit()).kind, "uncertain");
    assert.throws(() => discardUnsubmittedCommand(id)); assert.throws(() => finishCommand(id));
    const remounted = findCommand(id); assert.strictEqual(remounted, intent);
    assert.deepEqual(unresolvedCommands("payments.confirm").map(x => x.id), [id]);
    assert.throws(() => prepareCommand(id, { path: "/api/v1/orders/one/payment", method: "POST",
      operation: "payments.confirm", body: { amount: "100.00" } }));
    reportIdentityAvailability(false);
    assert.equal((await remounted.reconcile()).kind, "confirmed");
    assert.deepEqual(seen, [seen[0], seen[0]], "replay does not replace its original payload with a fresh balance");
    finishCommand(id); assert.equal(findCommand(id), null);
  } finally { globalThis.fetch = original; clearSessionClientState(); clearCommandIntents(); }
});

test("only never-dispatched commands may be discarded when an amount is edited; logout removes tab intents", () => {
  clearCommandIntents();
  const spec = { path: "/api/v1/orders/one/payment", method: "POST", operation: "payments.confirm", body: { amount: "1.00" } };
  prepareCommand("payment:one", spec); discardUnsubmittedCommand("payment:one");
  assert.equal(findCommand("payment:one"), null);
  prepareCommand("payment:one", spec); clearCommandIntents();
  assert.equal(findCommand("payment:one"), null); assert.deepEqual(unresolvedCommands("payments.confirm"), []);
});

test("a closed unsent full-payment dialog cannot override a later explicit installment amount", async () => {
  clearSessionClientState(); clearCommandIntents(); reportIdentityAvailability(false);
  const original = globalThis.fetch; const seen = [];
  globalThis.fetch = async (path, init) => path === "/api/v1/auth/csrf"
    ? Response.json({ headerName: "X-CSRF-TOKEN", token: "csrf" })
    : (seen.push(JSON.parse(init.body)), Response.json({ orderId: "one" }));
  try {
    const closed = preparePaymentCommand("one");
    const explicit = preparePaymentCommand("one", { amount: "5.00" });
    assert.notEqual(explicit.key, closed.key);
    assert.equal((await explicit.submit()).kind, "confirmed");
    assert.deepEqual(seen, [{ amount: "5.00" }]);
    finishCommand("payment:one");
  } finally { globalThis.fetch = original; clearSessionClientState(); clearCommandIntents(); }
});
