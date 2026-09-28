import assert from "node:assert/strict";
import test from "node:test";
import { validNewPassword } from "../src/features/auth/passwordPolicy.ts";

test("new passwords need eight characters, lower and upper case, and a digit", () => {
  assert.equal(validNewPassword("Abcdefg1"), true);
  assert.equal(validNewPassword("Abcdef1!"), true);
  for (const weak of ["Abcde1!", "abcdefgh1", "ABCDEFGH1", "Abcdefgh", "        ",
    "Abcdef1".repeat(19)]) assert.equal(validNewPassword(weak), false, weak);
});
