import { ApiError, apiRequest, apiUpload } from "../../shared/api/client.ts";
import { versionHeader } from "../../shared/api/commands.ts";
import type { TaskAttachmentView } from "./attachmentsApi.ts";

export type AttachmentKind = "DESIGN" | "MOCKUP";
export type DraftFile = {
  localId: string;
  kind: AttachmentKind;
  name: string;
  byteSize: number;
  mimeClassification: string;
  state: "uploading" | "staged" | "retained" | "error";
  progress: number;
  uploadId?: string;
  retainedFileId?: string;
  file?: File;
  error?: string;
};

export type StagedUpload = {
  uploadId: string;
  status: "STAGED";
  byteSize: number;
  expiresAt: string;
};

export type UploadCapacity = { level: "NORMAL" | "WARNING" | "CRITICAL" | "BLOCKED";
  messageAr: string };
export type TaskOption = { code: string; label: string };

export function getTaskOptions(signal?: AbortSignal): Promise<TaskOption[]> {
  return apiRequest<TaskOption[]>("/api/v1/tasks/options", { signal, activity: "background" });
}

export function getUploadCapacity(): Promise<UploadCapacity> {
  return apiRequest<UploadCapacity>("/api/v1/uploads/capacity");
}

export type TaskDraftRequest = {
  title: string;
  description: string | null;
  conditions: string | null;
  applicationOptions: string[];
  attachments: { uploadId?: string; retainedFileId?: string;
    kind: AttachmentKind; position: number }[];
};

export type SavedTask = { id: string; displayNumber: string; version: number };

export function retainedFiles(files: TaskAttachmentView[]): DraftFile[] {
  return files.map((file) => ({ localId: file.id, kind: file.kind,
    name: file.originalName, byteSize: file.byteSize,
    mimeClassification: file.mimeClassification, state: "retained",
    progress: 100, retainedFileId: file.id }));
}

export function taskDraft(title: string, description: string, conditions: string,
    applicationOptions: string[], files: DraftFile[]): TaskDraftRequest {
  if (title.trim().length === 0 || title.trim().length > 200) {
    throw new Error("عنوان المهمة مطلوب وبحد أقصى ٢٠٠ حرف.");
  }
  if (description.length > 5000 || conditions.length > 2000) {
    throw new Error("وصف المهمة أو شروطها يتجاوزان الحد المسموح.");
  }
  if (files.length < 1 || files.length > 10 || !files.some((file) => file.kind === "DESIGN")) {
    throw new Error("أرفق ملف تصميم واحداً على الأقل وبحد أقصى عشرة مرفقات.");
  }
  if (files.some((file) => file.state !== "staged" && file.state !== "retained")) {
    throw new Error("انتظر اكتمال الرفع المؤقت أو ألغِ الملف المتعثر قبل حفظ المهمة.");
  }
  return { title: title.trim(), description: description.trim() || null,
    conditions: conditions.trim() || null, applicationOptions,
    attachments: files.map((file, index) => ({
      ...(file.uploadId ? { uploadId: file.uploadId } : {}),
      ...(file.retainedFileId ? { retainedFileId: file.retainedFileId } : {}),
      kind: file.kind, position: index + 1,
    })) };
}

export function stageTaskFile(file: File, progress: (sent: number, total: number) => void,
    signal: AbortSignal): Promise<StagedUpload> {
  if (file.size < 1 || file.size > 100_000_000) {
    throw new Error("حجم الملف يجب أن يكون من ١ إلى ١٠٠٬٠٠٠٬٠٠٠ بايت.");
  }
  return apiUpload<StagedUpload>("/api/v1/uploads", file, progress, signal);
}

export function cancelTaskUpload(uploadId: string): Promise<void> {
  return apiRequest<void>(`/api/v1/uploads/${encodeURIComponent(uploadId)}`,
    { method: "DELETE" });
}

export function updateTask(id: string, version: number, request: TaskDraftRequest): Promise<SavedTask> {
  return apiRequest<SavedTask>(`/api/v1/tasks/${encodeURIComponent(id)}`, {
    method: "PUT", headers: { "Content-Type": "application/json",
      "If-Match": versionHeader(version) }, body: JSON.stringify(request),
  });
}

export function taskError(error: unknown): string {
  return error instanceof ApiError || error instanceof Error
    ? error.message : "تعذر الاتصال بالخادم المحلي.";
}
