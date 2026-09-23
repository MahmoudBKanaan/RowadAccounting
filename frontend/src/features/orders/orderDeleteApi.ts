import { apiRequest } from "../../shared/api/client";
import { versionHeader } from "../../shared/api/commands";
import { getOrder, type OrderDetail } from "./ordersApi";

export type OrderDeleteDetail = OrderDetail;

export function getOrderForDelete(id: string, signal?: AbortSignal) {
  return getOrder(id, signal);
}

export function deleteEligibleOrder(order: OrderDeleteDetail) {
  return apiRequest<void>(`/api/v1/orders/${encodeURIComponent(order.id)}`,
    { method: "DELETE", headers: { "If-Match": versionHeader(order.version) } });
}
