import assert from "node:assert/strict";
import test from "node:test";
import { SoundManager } from "../src/shared/notifications/SoundManager.ts";

const me = (id, permissions) => ({ id, username: id, displayName: id,
  mustChangePassword: false, protectedManager: false, permissions,
  maintenanceActive: false });
const notice = (eventId, type, entityId) => ({ eventId, type, entityId,
  entityVersion: 1 });

function fixture(block = false) {
  const calls = [];
  const manager = new SoundManager((source) => ({ preload: "", currentTime: 0,
    pause() {}, async play() {
      calls.push(source);
      if (block) throw new Error("autoplay blocked");
    } }));
  return { manager, calls };
}

test("technician new-task sound defaults on and plays once across duplicate and replay notices", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  assert.equal(manager.snapshot().active, true);
  await manager.handleNotice(notice(2, "TASK_CREATED", "task"), false,
    async () => null, null);
  await manager.handleNotice(notice(3, "TASK_CREATED", "task"), false,
    async () => null, null);
  await manager.handleNotice(notice(4, "TASK_CREATED", "old-task"), true,
    async () => null, null);
  await manager.handleNotice(notice(5, "TASK_UPDATED", "task"), false,
    async () => null, null);
  await manager.handleNotice(notice(6, "TASK_STARTED", "task"), false,
    async () => null, null);
  await manager.handleNotice(notice(7, "TASK_COMPLETED", "task"), false,
    async () => "creator", null);
  assert.equal(calls.length, 1);
  assert.ok(calls.every((path) => path.startsWith("/assets/sounds/")));
});

test("task creator hears completion by default, but not creation or state updates", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("creator", ["tasks.create", "tasks.read.own"]));
  assert.equal(manager.snapshot().active, true);
  for (const [eventId, type, entityId] of [
    [1, "TASK_CREATED", "mine"], [2, "TASK_UPDATED", "mine"],
    [3, "TASK_STARTED", "mine"], [4, "TASK_COMPLETED", "another"],
  ]) {
    await manager.handleNotice(notice(eventId, type, entityId), false,
      async () => entityId === "mine" ? "creator" : "another-user", null);
  }
  assert.equal(calls.length, 0);
  await manager.handleNotice(notice(5, "TASK_COMPLETED", "mine"), false,
    async () => "creator", null);
  await manager.handleNotice(notice(6, "TASK_COMPLETED", "mine"), false,
    async () => "creator", null);
  assert.equal(calls.length, 1);
  assert.ok(calls[0].includes("task-completed.wav?v="));
});

test("accounts without task access remain opt-in and technician opt-out survives refresh", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("cashier", ["orders.read.all"]));
  assert.equal(manager.snapshot().active, false);
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  assert.equal(manager.snapshot().active, true);
  manager.deactivate();
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  assert.equal(manager.snapshot().active, false);
  await manager.handleNotice(notice(12, "TASK_CREATED", "task"), false,
    async () => null, null);
  assert.equal(calls.length, 0);
});

test("a task creator retains default completion alerts with read access after create is revoked", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("creator", ["tasks.read.own"]));
  assert.equal(manager.snapshot().active, true);
  await manager.handleNotice(notice(13, "TASK_COMPLETED", "older-task"), false,
    async () => "creator", null);
  assert.equal(calls.length, 1);
  assert.ok(calls[0].includes("task-completed.wav?v="));
});

test("terminal task sound requires confirmed creator even with read-all grant", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("cashier", ["tasks.read.all"]));
  await manager.activate();
  await manager.handleNotice(notice(5, "TASK_COMPLETED", "mine"), false,
    async () => "cashier", null);
  await manager.handleNotice(notice(6, "TASK_FAILED", "other"), false,
    async () => "employee", null);
  await manager.handleNotice(notice(7, "TASK_FAILED", "mine-again"), false,
    async () => "cashier", null);
  assert.equal(calls.length, 3);
  assert.ok(calls[1].includes("task-completed.wav?v="));
  assert.ok(calls[2].includes("task-failed.wav?v="));
});

test("financial sounds are opt-in and restricted to the open order", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("cashier", ["orders.read.all", "payments.confirm"]));
  await manager.activate();
  await manager.handleNotice(notice(7, "ORDER_PAID", "order-a"), false,
    async () => null, "order-a");
  manager.setFinancialEnabled(true);
  await manager.handleNotice(notice(8, "ORDER_PAID", "order-b"), false,
    async () => null, "order-a");
  await manager.handleNotice(notice(9, "ORDER_REFUNDED", "order-a"), false,
    async () => null, "order-a");
  assert.equal(calls.length, 2);
  assert.ok(calls[1].includes("task-failed.wav?v="));
});

test("blocked playback is shown in Arabic and logout clears activation and identities", async () => {
  const { manager, calls } = fixture(true);
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  assert.equal(await manager.activate(), false);
  assert.match(manager.snapshot().message, /تعذر تشغيل الصوت/);
  assert.equal(manager.snapshot().active, false);
  manager.summarizeBacklog();
  assert.match(manager.snapshot().message, /دون تكرار الأصوات/);
  manager.reset();
  assert.deepEqual(manager.snapshot(), { active: false, financialEnabled: false, message: "" });
  await manager.handleNotice(notice(10, "TASK_CREATED", "task"), false,
    async () => null, null);
  assert.equal(calls.length, 1);
});

test("playback errors distinguish browser blocking from an unreadable sound file", async () => {
  for (const [reason, expected] of [
    ["NotAllowedError", /حظر المتصفح تشغيل الصوت/],
    ["NotSupportedError", /ملف صوت التنبيه غير متاح/],
  ]) {
    const manager = new SoundManager(() => ({ preload: "", currentTime: 0,
      pause() {}, async play() { throw new DOMException("Playback failed", reason); } }));
    manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
    assert.equal(await manager.activate(), false);
    assert.match(manager.snapshot().message, expected);
  }
});

test("deactivation stops sound and keeps later notices silent until another gesture", async () => {
  let pauses = 0;
  const calls = [];
  const manager = new SoundManager((source) => ({ preload: "", currentTime: 0,
    pause() { pauses += 1; }, async play() { calls.push(source); } }));
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  await manager.activate();
  manager.deactivate();
  assert.equal(manager.snapshot().active, false);
  assert.ok(pauses > 0);
  await manager.handleNotice(notice(20, "TASK_CREATED", "new"), false,
    async () => null, null);
  assert.equal(calls.length, 1);
  await manager.activate();
  await manager.handleNotice(notice(21, "TASK_CREATED", "newer"), false,
    async () => null, null);
  assert.equal(calls.length, 3);
});

test("same-account grant revocation removes financial opt-in and cancels pending creator lookup", async () => {
  const { manager, calls } = fixture();
  manager.setIdentity(me("cashier", ["orders.read.all", "payments.confirm", "tasks.read.all"]));
  await manager.activate();
  manager.setFinancialEnabled(true);
  assert.equal(manager.snapshot().financialEnabled, true);
  let finishLookup;
  const pending = manager.handleNotice(notice(30, "TASK_COMPLETED", "task"), false,
    () => new Promise((resolve) => { finishLookup = resolve; }), null);
  manager.setIdentity(me("cashier", ["orders.read.all", "tasks.read.all"]));
  assert.equal(manager.snapshot().financialEnabled, false);
  finishLookup("cashier");
  await pending;
  await manager.handleNotice(notice(31, "ORDER_PAID", "order"), false,
    async () => null, "order");
  assert.equal(calls.length, 1);
});

test("late playback resolution cannot reactivate a logged-out tab", async () => {
  let finishPlayback;
  const manager = new SoundManager(() => ({ preload: "", currentTime: 0,
    pause() {}, play() { return new Promise((resolve) => { finishPlayback = resolve; }); } }));
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  const activation = manager.activate();
  manager.reset();
  finishPlayback();
  assert.equal(await activation, false);
  assert.deepEqual(manager.snapshot(), { active: false, financialEnabled: false, message: "" });
});

test("an interrupted older playback does not disable a successful newer sound", async () => {
  let rejectFirst;
  let plays = 0;
  const manager = new SoundManager(() => ({ preload: "", currentTime: 0,
    pause() {}, play() {
      plays += 1;
      return plays === 1 ? new Promise((_, reject) => { rejectFirst = reject; })
        : Promise.resolve();
    } }));
  manager.setIdentity(me("tech", ["tasks.read.all", "tasks.start"]));
  const older = manager.activate();
  assert.equal(await manager.activate(), true);
  rejectFirst(new Error("interrupted"));
  assert.equal(await older, false);
  assert.equal(manager.snapshot().active, true);
});
