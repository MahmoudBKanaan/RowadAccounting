import assert from "node:assert/strict";
import test from "node:test";

test("the local runner propagates a deliberately failing frontend test", () => {
  assert.notEqual(process.env.ROWAD_TEST_INJECT_FAILURE, "1", "injected runner failure");
});
