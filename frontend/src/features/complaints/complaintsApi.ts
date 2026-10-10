import { apiRequest, apiUpload } from "../../shared/api/client.ts";

export type ComplaintType = { code: string; labelAr: string };
export type ComplaintSummary = { id: string; typeCode: string; title: string;
  anonymous: boolean; creatorName: string | null; createdAt: string; attachmentCount: number;
  status: "PENDING" | "ACCEPTED" | "REJECTED"; decisionReply: string | null;
  decidedAt: string | null; version: number };
export type ComplaintDetail = { complaint: ComplaintSummary; body: string;
  attachments: { id: string; name: string; byteSize: number }[] };
export type ComplaintPage = { items: ComplaintSummary[]; page: number; size: number;
  totalElements: number };
export type StagedComplaintFile = { uploadId: string; status: "STAGED";
  byteSize: number; expiresAt: string };

export const complaintTypes = () => apiRequest<ComplaintType[]>("/api/v1/complaints/types");
export type ComplaintFilters = { status: "ALL" | ComplaintSummary["status"];
  typeCode: string; search: string; anonymous: "ALL" | "true" | "false";
  from: string; to: string };
export const complaintList = (page: number, filters: ComplaintFilters) => {
  const params = new URLSearchParams({ page: String(page), size: "20",
    status: filters.status });
  if (filters.typeCode) params.set("typeCode", filters.typeCode);
  if (filters.search.trim()) params.set("search", filters.search.trim());
  if (filters.anonymous !== "ALL") params.set("anonymous", filters.anonymous);
  if (filters.from) params.set("from", filters.from);
  if (filters.to) params.set("to", filters.to);
  return apiRequest<ComplaintPage>(`/api/v1/complaints?${params}`);
};
export const myComplaints = (page: number) => apiRequest<ComplaintPage>(
  `/api/v1/complaints/mine?page=${page}&size=20`);
export const complaintDetail = (id: string) => apiRequest<ComplaintDetail>(
  `/api/v1/complaints/${encodeURIComponent(id)}`);
export const decideComplaint = (id: string, request: { status: "ACCEPTED" | "REJECTED";
  reply: string; version: number }) => apiRequest<ComplaintDetail>(
  `/api/v1/complaints/${encodeURIComponent(id)}/decision`,
  { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify(request) });
export type ComplaintDraft = { anonymous: boolean; typeCode: string;
  title: string; body: string; uploadIds: string[] };
export const sendComplaint = (request: ComplaintDraft, onDispatch?: () => void) => apiRequest<{ id: string; createdAt: string }>(
  "/api/v1/complaints", { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify(request), onDispatch });
export const stageComplaintFile = (file: File, signal: AbortSignal,
  progress: (sent: number, total: number) => void) => apiUpload<StagedComplaintFile>(
  "/api/v1/uploads", file, progress, signal);
export const cancelComplaintFile = (id: string) => apiRequest<void>(
  `/api/v1/uploads/${encodeURIComponent(id)}`, { method: "DELETE" });
export const complaintFilePath = (complaintId: string, fileId: string) =>
  `/api/v1/complaints/${encodeURIComponent(complaintId)}/files/${encodeURIComponent(fileId)}`;
