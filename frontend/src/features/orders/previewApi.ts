import { apiRequest } from "../../shared/api/client.ts";
import type { OrderLineInput } from "./ordersApi";

export type OrderPreviewInput = {
  orderId?: string;
  orderVersion?: number;
  pricingMode: "CATALOG" | "MANUAL";
  discountPercent: 0 | 5 | 10;
  items: { catalogItemId: string; catalogVersion?: number; quantity: string;
    unitPriceGross?: string; savedLineId?: string; refreshCatalog?: boolean;
    configuration?: OrderLineInput["configuration"] }[];
};

export type OrderPreviewLine = {
  position: number;
  catalogItemId: string;
  catalogVersion: number;
  nameAr: string;
  unit: string;
  categoryCode: string;
  kind: "PRODUCT" | "SERVICE";
  catalogUnitGross: string;
  appliedUnitGross: string;
  quantity: string;
  grossBeforeDiscount: string;
  discountAmount: string;
  netAmount: string;
  vatAmount: string;
  grossAfterDiscount: string;
  itemCount: number;
  lengthCm: string | null;
  widthCm: string | null;
  lineDiscountPercent: number;
  manualPriceUsed: boolean;
  selectedOptionLabels: string;
};

export type OrderPreview = {
  pricingMode: "CATALOG" | "MANUAL";
  discountPercent: number;
  lines: OrderPreviewLine[];
  totalBeforeDiscount: string;
  discountAmount: string;
  netAmount: string;
  vatAmount: string;
  grossTotal: string;
  manualReviewRequired: boolean;
};

/** A calculation request, never a create/payment command or saved state. */
export function fetchOrderPreview(input: OrderPreviewInput,
  signal?: AbortSignal): Promise<OrderPreview> {
  return apiRequest<OrderPreview>("/api/v1/orders/preview", {
    method: "POST", activity: "background", signal,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(input),
  });
}
