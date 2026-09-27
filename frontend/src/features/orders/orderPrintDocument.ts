import type { OrderDetail } from "./ordersApi";

type PrintOrder = Pick<OrderDetail, "id" | "status" | "payment">;

/** Payment state selects the primary print document; opening it stays read-only. */
export function orderPrintDocument(order: PrintOrder):
  { kind: "quotation"; orderId: string } |
  { kind: "receipts"; documentId: string } | null {
  if (order.status === "PENDING_PAYMENT") {
    return { kind: "quotation", orderId: order.id };
  }
  return order.payment?.receiptId
    ? { kind: "receipts", documentId: order.payment.receiptId }
    : null;
}
