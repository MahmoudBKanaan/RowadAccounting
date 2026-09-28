import assert from "node:assert/strict";
import test from "node:test";
import { orderPrintDocument } from "../src/features/orders/orderPrintDocument.ts";

const payment = { receiptId: "receipt-1" };

test("the order print action offers a quotation immediately while payment is pending", () => {
  assert.deepEqual(orderPrintDocument({ id: "order-1", status: "PENDING_PAYMENT", payment: null }),
    { kind: "quotation", orderId: "order-1" });
});

test("payment switches the print action to the payment document", () => {
  for (const status of ["PARTIALLY_PAID", "PAID", "REFUNDED"]) {
    assert.deepEqual(orderPrintDocument({ id: "order-1", status, payment }),
      { kind: "receipts", documentId: "receipt-1" });
  }
  assert.equal(orderPrintDocument({ id: "order-1", status: "PAID", payment: null }), null);
});
