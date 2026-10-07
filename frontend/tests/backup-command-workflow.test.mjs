import assert from "node:assert/strict";
import test from "node:test";
import { backupCommandActive, canStartBackup, canVerifyBackupRestore,
  visibleBackupCommand } from "../src/features/operations/backupCommandWorkflow.ts";

const previous = { availability: "CURRENT", requestId: "previous", action: "BACKUP",
  state: "SUCCEEDED", atUtc: "2026-09-27T11:00:00Z" };
const accepted = { availability: "CURRENT", requestId: "accepted", action: "RESTORE_VERIFY",
  state: "QUEUED", atUtc: "2026-09-27T12:00:00Z" };

test("an accepted request remains queued across stale polls and blocks overlapping commands", () => {
  const visible = visibleBackupCommand(previous, accepted);
  assert.deepEqual(visible, accepted);
  assert.equal(backupCommandActive(visible), true);
  assert.equal(canStartBackup(visible, false), false);
  assert.equal(canVerifyBackupRestore(visible, false, previous.atUtc), false);
});

test("matching host status replaces the accepted state throughout the workflow", () => {
  for (const state of ["QUEUED", "RUNNING", "SUCCEEDED", "FAILED"]) {
    const observed = { ...accepted, state };
    assert.deepEqual(visibleBackupCommand(observed, accepted), observed);
    assert.equal(backupCommandActive(observed), state === "QUEUED" || state === "RUNNING");
  }
});

test("host unavailability takes precedence over a locally accepted request", () => {
  const unavailable = { availability: "UNAVAILABLE", requestId: null, action: null,
    state: "UNAVAILABLE", atUtc: null };
  assert.deepEqual(visibleBackupCommand(unavailable, accepted), unavailable);
  assert.equal(canStartBackup(unavailable, false), false);
});

test("restore requires a verified backup; submission and active work disable both actions", () => {
  assert.equal(canStartBackup(previous, false), true);
  assert.equal(canStartBackup(previous, true), false);
  assert.equal(canVerifyBackupRestore(previous, false, null), false);
  assert.equal(canVerifyBackupRestore(previous, false, previous.atUtc), true);
  assert.deepEqual(visibleBackupCommand(previous, null), previous);
});
