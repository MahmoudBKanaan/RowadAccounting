import { ApiError, apiRequest, apiUpload } from "../../shared/api/client.ts";
import { versionHeader } from "../../shared/api/commands.ts";
import type { TaskAttachmentView } from "./attachmentsApi.ts";

export type AttachmentKind = "DESIGN" | "MOCKUP";
export const MAX_TASK_FILE_BYTES = 20_000_000;
export const TASK_FILE_SIZE_ERROR_AR = "حجم الملف يجب أن يكون من ١ إلى ٢٠٬٠٠٠٬٠٠٠ بايت (٢٠ ميجابايت).";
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
  orderLineId?: string;
  file?: File;
  error?: string;
  expired?: boolean;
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
export type EligibleOrder = { id: string; number: string; customerName: string;
  availableItems: number; itemNames: string };
export type TaskOrderItem = { orderId: string; orderNumber: string; orderLineId: string;
  position: number; nameAr: string; unit: string; quantity: string; itemCount: number;
  lengthCm: string | null; widthCm: string | null; selectedOptionLabels: string;
  note: string | null; grossAmount: string | null; available: boolean };

export function getEligibleOrders(search: string, signal?: AbortSignal): Promise<EligibleOrder[]> {
  return apiRequest<EligibleOrder[]>(`/api/v1/tasks/eligible-orders?search=${encodeURIComponent(search)}`,
    { signal, activity: "background" });
}

export function getOrderItems(orderId: string, signal?: AbortSignal): Promise<TaskOrderItem[]> {
  return apiRequest<TaskOrderItem[]>(
    `/api/v1/tasks/order-items?orderId=${encodeURIComponent(orderId)}`,
    { signal, activity: "background" });
}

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
  orderId: string | null;
  orderLineIds: string[];
  deliveryHours: number | null;
  attachments: { uploadId?: string; retainedFileId?: string;
    kind: AttachmentKind; position: number; orderLineId?: string }[];
  lineOptions?: { orderLineId: string; optionCodes: string[] }[];
};

export type SavedTask = { id: string; displayNumber: string; version: number };

export function retainedFiles(files: TaskAttachmentView[]): DraftFile[] {
  return files.map((file) => ({ localId: file.id, kind: file.kind,
    name: file.downloadName, byteSize: file.byteSize,
    mimeClassification: file.mimeClassification, state: "retained",
    progress: 100, retainedFileId: file.id, orderLineId: file.orderLineId ?? undefined,
    expired: file.expired }));
}

export function taskDraft(title: string, description: string, conditions: string,
    applicationOptions: string[], files: DraftFile[], orderId: string | null = null,
    orderLineIds: string[] = [], requireOrderItems = false,
    deliveryHours: string | number | null = null,
    lineOptions: { orderLineId: string; optionCodes: string[] }[] = []): TaskDraftRequest {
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
  if (files.some((file) => file.expired)) {
    throw new Error("انتهت صلاحية مرفق بعد ٢٥ يوماً. أزل الملف وأرفق نسخة جديدة قبل حفظ المهمة.");
  }
  if (requireOrderItems && (!orderId || orderLineIds.length === 0)) {
    throw new Error("اختر طلباً وبنداً محفوظاً واحداً على الأقل للمهمة.");
  }
  if (orderLineIds.length > 100 || new Set(orderLineIds).size !== orderLineIds.length
      || (!orderId && orderLineIds.length > 0)) {
    throw new Error("اختر بنوداً غير مكررة من طلب واحد.");
  }
  const selectedLines = new Set(orderLineIds);
  if (files.some((file) => file.orderLineId && !selectedLines.has(file.orderLineId))
      || lineOptions.some((item) => !selectedLines.has(item.orderLineId))
      || new Set(lineOptions.map((item) => item.orderLineId)).size !== lineOptions.length) {
    throw new Error("الملفات أو خيارات التطبيق مرتبطة ببند غير محدد.");
  }
  const hours = deliveryHours === null || deliveryHours === "" ? null : Number(deliveryHours);
  if (((requireOrderItems || orderId) && hours === null) || (hours !== null
      && (!Number.isInteger(hours) || hours < 1 || hours > 8760))) {
    throw new Error("أدخل مهلة التسليم بالساعات، عدداً صحيحاً بين ١ و٨٧٦٠.");
  }
  return { title: title.trim(), description: description.trim() || null,
    conditions: conditions.trim() || null, applicationOptions, orderId, orderLineIds,
    lineOptions,
    deliveryHours: hours,
    attachments: files.map((file, index) => ({
      ...(file.uploadId ? { uploadId: file.uploadId } : {}),
      ...(file.retainedFileId ? { retainedFileId: file.retainedFileId } : {}),
      ...(file.orderLineId ? { orderLineId: file.orderLineId } : {}),
      kind: file.kind, position: index + 1,
    })) };
}

export function stageTaskFile(file: File, progress: (sent: number, total: number) => void,
    signal: AbortSignal): Promise<StagedUpload> {
  if (file.size < 1 || file.size > MAX_TASK_FILE_BYTES) {
    throw new Error(TASK_FILE_SIZE_ERROR_AR);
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
