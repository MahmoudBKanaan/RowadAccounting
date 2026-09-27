import { apiRequest } from "../../shared/api/client.ts";
import { versionHeader } from "../../shared/api/commands.ts";
import { requirePageResult, type PageResult } from "../../shared/tables/page.ts";

export type ReviewStatus = "PENDING" | "INVESTIGATING" | "ACCEPTED";
export type ReviewFilter = "OPEN" | ReviewStatus | "ALL";
export type ReviewSummary = {
  id: string; number: string; customerName: string | null; creatorName: string;
  financialStatus: string; invoiceIssued: boolean; grossTotal: string;
  reviewStatus: ReviewStatus; reviewNote: string | null;
  reviewerName: string | null; reviewedAt: string | null;
  createdAt: string; updatedAt: string; version: number; reviewVersion: number;
  manualLineCount: number;
};
export type ReviewDetail = {
  order: ReviewSummary;
  manualLines: { position: number; nameAr: string; unit: string;
    catalogUnitGross: string; appliedUnitGross: string; quantity: string;
    selectedOptionLabels: string; note: string | null }[];
  history: { action: "ACCEPT" | "INVESTIGATE" | "RESET";
    actorName: string; note: string | null; orderVersion: number; createdAt: string }[];
};

export async function listOrderReviews(state: ReviewFilter, page: number, size = 20,
    signal?: AbortSignal): Promise<PageResult<ReviewSummary>> {
  const query = new URLSearchParams({ state, page: String(page), size: String(size) });
  const result = await apiRequest<PageResult<ReviewSummary>>(
    `/api/v1/order-reviews?${query}`, { signal, activity: "background" });
  return requirePageResult(result, page, size);
}

export function getOrderReview(id: string, signal?: AbortSignal): Promise<ReviewDetail> {
  return apiRequest<ReviewDetail>(`/api/v1/order-reviews/${encodeURIComponent(id)}`,
    { signal, activity: "background" });
}

export function decideOrderReview(id: string, reviewVersion: number,
    action: "ACCEPT" | "INVESTIGATE", note: string): Promise<ReviewDetail> {
  return apiRequest<ReviewDetail>(
    `/api/v1/order-reviews/${encodeURIComponent(id)}/decision`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "If-Match": versionHeader(reviewVersion) },
      body: JSON.stringify({ action, note: note.trim() || null }),
    });
}
