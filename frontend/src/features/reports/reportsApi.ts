import { apiRequest } from "../../shared/api/client";

export type ReportField = { key: string; label: string };
export type ReportResult<Row> = {
  type: string;
  title: string;
  columns: ReportField[];
  summaries: ReportField[];
  rows: Row[];
  totals: Record<string, unknown>;
  filterDescription: Record<string, string>;
  dateBasis: string;
  dateBasisLabel: string;
  page: number;
  size: number;
  totalElements: number;
};

export type OrderRegisterRow = {
  id: string; number: string; creator: string; customer: string | null;
  customerPhone: string | null; status: "PENDING_PAYMENT" | "PARTIALLY_PAID" | "PAID" | "REFUNDED";
  issued: boolean; discount: string; net: string; vat: string; gross: string;
  createdAt: string; issuedAt: string | null; updatedAt: string;
};

export type CurrentPositionRow = {
  status: "PENDING_PAYMENT" | "PARTIALLY_PAID" | "PAID" | "REFUNDED";
  label: string; orderCount: number; gross: string;
};

export type PaymentRefundActivityRow = {
  id: string; orderId: string; orderNumber: string;
  eventType: "PAYMENT" | "REFUND"; actorId: string; actor: string;
  occurredAt: string; gross: string; signedGross: string;
};

export type EmployeeSalesRow = {
  creatorId: string; creator: string; orderCount: number;
  createdValue: string; issuedValue: string; paidValue: string;
  pendingValue: string; refundedValue: string; discount: string;
};

export type ProductServiceRow = {
  itemId: string; categoryId: string; item: string; category: string;
  kind: "PRODUCT" | "SERVICE"; unit: string; quantity: string;
  net: string; vat: string; gross: string; discount: string;
};

export type InternalVatRow = {
  source: "ORIGINAL_ISSUED" | "PAYMENT" | "REFUND" | "CURRENT_NON_REFUNDED";
  label: string; count: number; net: string; vat: string; gross: string;
};

export type ReportCountGroup = { key: string; label: string; count: number };
export type TaskOverviewRow = {
  id: string; taskNumber: string; status: "CREATED" | "IN_PROGRESS" | "COMPLETED" | "FAILED";
  creator: string; technician: string | null; option: string | null;
  failureReason: string | null; createdAt: string; startedAt: string | null;
  endedAt: string | null; queueWaitSeconds: string | null;
  executionSeconds: string | null;
};
export type TechnicianActivityRow = {
  technicianId: string; technician: string; startedCount: number;
  completedCount: number; failedCount: number; activeCount: number;
  meanQueueWait: string | null; meanDuration: string | null;
  medianDuration: string | null;
};

export type ReportKey = "order-register" | "current-financial-position"
    | "payment-refund-activity" | "sales-by-employee" | "products-services"
    | "internal-vat" | "task-overview"
    | "technician-activity";

export function getReport<Row>(type: ReportKey,
    filters: URLSearchParams, signal?: AbortSignal): Promise<ReportResult<Row>> {
  const query = filters.toString();
  return apiRequest<ReportResult<Row>>(`/api/v1/reports/${type}${query ? `?${query}` : ""}`,
    { signal });
}
