import { apiRequest } from "../../shared/api/client";
import { CommandIntent, versionHeader } from "../../shared/api/commands";
import { requirePageResult, type PageResult } from "../../shared/tables/page";

export type OrderLineInput = {
  catalogItemId: string;
  catalogVersion?: number;
  savedLineId?: string;
  quantity: string;
  note: string | null;
  unitPriceGross?: string;
  refreshCatalog?: boolean;
  configuration?: {
    itemCount: number;
    lengthCm: string | null;
    widthCm: string | null;
    selectedOptionIds: string[];
    discountPercent: 0 | 5 | 10;
    manualUnitGross: string | null;
  };
};

export type OrderInput = {
  customerName: string | null;
  customerPhone: string | null;
  buyerVatNumber: string | null;
  buyerAddress: string | null;
  billingType?: "CUSTOMER" | "COMPANY";
  buyerIdType?: string | null;
  buyerIdNumber?: string | null;
  buyerStreet?: string | null;
  buyerBuildingNumber?: string | null;
  buyerDistrict?: string | null;
  buyerCity?: string | null;
  buyerPostalCode?: string | null;
  buyerCountryCode?: string | null;
  pricingMode: "CATALOG" | "MANUAL";
  discountPercent: 0 | 5 | 10;
  items: OrderLineInput[];
};

export type OrderDetail = {
  id: string;
  number: string;
  createdBy: string;
  creatorName: string;
  customerName: string | null;
  customerPhone: string | null;
  buyerVatNumber: string | null;
  buyerAddress: string | null;
  billingType: "CUSTOMER" | "COMPANY";
  buyerIdType: string | null;
  buyerIdNumber: string | null;
  buyerStreet: string | null;
  buyerBuildingNumber: string | null;
  buyerDistrict: string | null;
  buyerCity: string | null;
  buyerPostalCode: string | null;
  buyerCountryCode: string | null;
  status: "PENDING_PAYMENT" | "PARTIALLY_PAID" | "PAID" | "REFUNDED";
  pricingMode: "CATALOG" | "MANUAL";
  discountPercent: number;
  manualReviewRequired: boolean;
  reviewStatus: "NONE" | "PENDING" | "INVESTIGATING" | "ACCEPTED";
  invoiceIssued: boolean;
  invoice: { id: string; number: string; issuedBy: string; issuedAt: string } | null;
  payment: { id: string; confirmedBy: string; confirmedByName: string; paidAt: string; netAmount: string;
    vatAmount: string; grossAmount: string; receiptId: string | null;
    receiptNumber: string | null } | null;
  payments: NonNullable<OrderDetail["payment"]>[];
  paidTotal: string;
  remainingBalance: string;
  refund: { id: string; confirmedBy: string; confirmedByName: string; refundedAt: string; note: string | null;
    netAmount: string; vatAmount: string; grossAmount: string } | null;
  totalBeforeDiscount: string;
  discountAmount: string;
  netAmount: string;
  vatAmount: string;
  grossTotal: string;
  createdAt: string;
  updatedAt: string;
  version: number;
  lines: {
    id: string; position: number; catalogItemId: string; catalogVersion: number | null;
    categoryCode: string; categoryNameAr: string; kind: "PRODUCT" | "SERVICE";
    nameAr: string; unit: string; catalogUnitGross: string;
    appliedUnitGross: string; quantity: string; note: string | null;
    itemCount: number; lengthCm: number | string | null; widthCm: number | string | null;
    lineDiscountPercent: number; manualPriceUsed: boolean;
    selectedOptionIds: string; selectedOptionLabels: string;
    vatRatePercent: number; grossBeforeDiscount: string; discountAmount: string;
    netAmount: string; vatAmount: string; grossAfterDiscount: string;
    taskId: string | null; taskDisplayNumber: string | null; taskStatus: string | null;
  }[];
  availableActions: { name: string; permitted: boolean; reason: string | null }[];
};

export type SavedOrder = { id: string; number: string; grossTotal: string; version: number };

export type IssuedInvoice = { id: string; orderId: string; number: string;
  issuedBy: string; issuedAt: string; renderState: "PENDING" | "READY" | "FAILED";
  orderVersion: number };

export type DocumentRenderStatus = {
  documentId: string; documentType: "INVOICE" | "RECEIPT"; number: string;
  renderState: "PENDING" | "READY" | "FAILED";
  jobState: "PENDING" | "RUNNING" | "RETRY" | "SUCCEEDED" | "FAILED";
  attempts: number; maxAutomaticAttempts: number; nextAttemptAt: string | null;
  message: string; canRetry: boolean;
};

export function getDocumentRenderStatus(kind: "invoices" | "receipts",
  id: string, signal?: AbortSignal) {
  return apiRequest<DocumentRenderStatus>(
    `/api/v1/${kind}/${encodeURIComponent(id)}/render`,
    { signal, activity: "background" });
}

export function retryDocumentRender(kind: "invoices" | "receipts", id: string) {
  return apiRequest<DocumentRenderStatus>(
    `/api/v1/${kind}/${encodeURIComponent(id)}/render-retry`, { method: "POST" });
}

export type OrderSummary = {
  id: string; number: string; createdBy: string; creatorName: string;
  customerName: string | null; customerPhone: string | null;
  status: OrderDetail["status"]; invoiceIssued: boolean;
  invoiceId: string | null; invoiceNumber: string | null; issuedAt: string | null;
  netAmount: string; vatAmount: string; grossTotal: string;
  paidTotal: string; remainingBalance: string;
  createdAt: string; updatedAt: string; version: number;
  manualReviewRequired: boolean;
  reviewStatus: OrderDetail["reviewStatus"];
  availableActions: OrderDetail["availableActions"];
};

export type OrderListFilters = {
  page: number; size: number; search: string;
  status?: OrderDetail["status"];
  issueState?: "ISSUED" | "UNISSUED";
  customerPhone?: string;
  createdFrom?: string; createdTo?: string;
  sort?: "createdAt:desc" | "createdAt:asc" | "number:desc" | "number:asc"
    | "status:desc" | "status:asc";
};

export async function listOrders(filters: OrderListFilters, signal?: AbortSignal):
  Promise<PageResult<OrderSummary>> {
  const query = new URLSearchParams({ page: String(filters.page), size: String(filters.size) });
  for (const key of ["search", "status", "issueState", "customerPhone",
    "createdFrom", "createdTo", "sort"] as const) {
    const value = filters[key];
    if (value) query.set(key, value);
  }
  const response = await apiRequest<PageResult<OrderSummary>>(
    `/api/v1/orders?${query}`, { signal, activity: "background" });
  return requirePageResult(response, filters.page, filters.size);
}

export function createOrderIntent(input: OrderInput) {
  return new CommandIntent<SavedOrder>({ operation: "orders.create",
    path: "/api/v1/orders", method: "POST", body: input });
}

export function getOrder(id: string, signal?: AbortSignal) {
  return apiRequest<OrderDetail>(`/api/v1/orders/${encodeURIComponent(id)}`,
    { signal, activity: "background" });
}

export function updateOrder(id: string, version: number, input: OrderInput) {
  return apiRequest<SavedOrder>(`/api/v1/orders/${encodeURIComponent(id)}`, {
    method: "PUT", headers: { "Content-Type": "application/json", "If-Match": versionHeader(version) },
    body: JSON.stringify(input),
  });
}
