import assert from "node:assert/strict";
import test from "node:test";
import { requiredText } from "../src/shared/forms/validation.ts";

test("required text returns Arabic errors", () => {
  const schema = requiredText("الاسم", 5);
  assert.equal(schema.safeParse(" ").error.issues[0].message, "الاسم مطلوب");
  assert.equal(
    schema.safeParse("اسمتجريبي").error.issues[0].message,
    "الاسم يجب ألا يتجاوز 5 حرفاً",
  );
  assert.equal(schema.parse(" رواد "), "رواد");
  assert.equal(requiredText("رمز", 1).parse("𐐷"), "𐐷");
});
