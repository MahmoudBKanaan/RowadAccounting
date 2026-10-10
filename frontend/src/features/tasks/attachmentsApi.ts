import { apiRequest } from "../../shared/api/client.ts";

export type TaskAttachmentView = {
  id: string;
  kind: "DESIGN" | "MOCKUP";
  originalName: string;
  downloadName: string;
  byteSize: number;
  mimeClassification: string;
  position: number;
  orderLineId: string | null;
  expiresAt?: string;
  expired?: boolean;
};

function filePath(id: string, action: "download" | "thumbnail"): string {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) {
    throw new Error("معرّف المرفق غير صالح.");
  }
  return `/api/v1/files/${encodeURIComponent(id)}/${action}`;
}

export function attachmentDownloadPath(id: string): string {
  return filePath(id, "download");
}

export async function fetchAttachmentThumbnail(id: string, signal: AbortSignal): Promise<Blob> {
  const blob = await apiRequest<Blob>(filePath(id, "thumbnail"), {
    method: "GET", responseType: "blob", activity: "background", signal,
  });
  if (blob.type !== "image/png" || blob.size > 2_000_000) {
    throw new Error("تعذر قراءة المعاينة الآمنة.");
  }
  return blob;
}
