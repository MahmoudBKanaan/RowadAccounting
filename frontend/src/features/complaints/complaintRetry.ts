import { ApiError } from "../../shared/api/client.ts";
import { sendComplaint, type ComplaintDetail, type ComplaintDraft } from "./complaintsApi.ts";

type Marker = { id: string; fingerprint: string; startedAt: string };
export type ComplaintAttemptState = { kind: "clear" } | { kind: "pending"; marker: Marker }
  | { kind: "unavailable" };
type Store = Pick<Storage, "getItem" | "setItem" | "removeItem">;
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const rejectionCodes = new Set(["COMPLAINT_INVALID", "MALFORMED_REQUEST", "UNAUTHENTICATED",
  "SESSION_REVOKED", "SESSION_EXPIRED",
  "FORBIDDEN", "CSRF_INVALID", "UPLOAD_NOT_FOUND", "UPLOAD_NOT_STAGED", "UPLOAD_EXPIRED",
  "UPLOAD_CHANGED", "UPLOAD_REFERENCE_INVALID", "COMPLAINT_UPLOAD_INVALID",
  "COMPLAINT_SESSION_CHANGED", "UNSUPPORTED_DESIGN_FILE"]);
export const complaintPendingMessage = "قد تكون الشكوى وصلت رغم عدم وصول الرد. لا تُعد إرسالها؛ حدّث شكاواي وافتح الشكوى المطابقة للتحقق من النص والمرفقات وتأكيد استلامها.";
const unavailableMessage = "تعذر تشغيل حماية تكرار الشكوى في هذا المتصفح. لم يُرسل طلب جديد؛ استخدم المتصفح المدعوم مع السماح بالتخزين المحلي.";

// Store only a digest and attempt metadata, never complaint text or file contents.
async function fingerprint(draft: Pick<ComplaintDraft, "anonymous" | "typeCode" | "title" | "body">,
    count: number): Promise<string> {
  const bytes = new TextEncoder().encode(JSON.stringify([draft.anonymous, draft.typeCode,
    draft.title.trim(), draft.body.trim(), count]));
  const hash = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(hash), (b) => b.toString(16).padStart(2, "0")).join("");
}

/** Conservative retry UX. This is not server idempotency or a financial command. */
export class ComplaintRetryGuard {
  readonly storageKey: string;
  private readonly store: Store | undefined;
  private readonly locks: Pick<LockManager, "request"> | undefined;
  constructor(store: Store | undefined, actorId: string,
      locks: Pick<LockManager, "request"> | undefined) {
    this.store = store;
    this.locks = locks;
    this.storageKey = `rowad:complaint-attempt:v1:${actorId}`;
  }

  read(): ComplaintAttemptState {
    if (!this.store || !this.locks) return { kind: "unavailable" };
    try {
      const raw = this.store.getItem(this.storageKey);
      if (raw === null) return { kind: "clear" };
      const marker = JSON.parse(raw) as Marker;
      if (!uuid.test(marker.id) || !/^[0-9a-f]{64}$/.test(marker.fingerprint)
          || !Number.isFinite(Date.parse(marker.startedAt))) return { kind: "unavailable" };
      return { kind: "pending", marker };
    } catch { return { kind: "unavailable" }; }
  }

  private clear(id: string): void {
    const current = this.read();
    if (current.kind !== "pending" || current.marker.id !== id) throw new Error(complaintPendingMessage);
    this.store!.removeItem(this.storageKey);
    if (this.read().kind !== "clear") throw new Error(unavailableMessage);
  }

  async submit(draft: ComplaintDraft, changed: () => void): Promise<void> {
    if (!this.locks) throw new Error(unavailableMessage);
    const digest = await fingerprint(draft, draft.uploadIds.length);
    await this.locks.request(this.storageKey, { ifAvailable: true }, async (lock) => {
      if (!lock) throw new Error("يوجد إرسال شكوى جارٍ في تبويب آخر. انتظر النتيجة ولا تكرر الإرسال.");
      const current = this.read();
      if (current.kind !== "clear") throw new Error(current.kind === "pending"
        ? complaintPendingMessage : unavailableMessage);
      let marker: Marker | undefined;
      try {
        const result = await sendComplaint(draft, () => {
          if (marker) return; // Only the API client's rejected-CSRF refresh may redispatch.
          marker = { id: crypto.randomUUID(), fingerprint: digest, startedAt: new Date().toISOString() };
          try { this.store!.setItem(this.storageKey, JSON.stringify(marker)); }
          catch { throw new Error(unavailableMessage); }
          const saved = this.read();
          if (saved.kind !== "pending" || saved.marker.id !== marker.id) throw new Error(unavailableMessage);
          changed(); // Persist before fetch, including reloads and other tabs.
        });
        if (!uuid.test(result?.id) || !Number.isFinite(Date.parse(result?.createdAt))) {
          throw new Error(complaintPendingMessage);
        }
        if (marker) this.clear(marker.id);
      } catch (failure) {
        if (marker && failure instanceof ApiError && failure.status >= 400 && failure.status < 500
            && rejectionCodes.has(failure.detail.code)) this.clear(marker.id);
        const state = this.read();
        if (state.kind === "pending") throw new Error(complaintPendingMessage);
        if (state.kind === "unavailable") throw new Error(unavailableMessage);
        throw failure;
      } finally { changed(); }
    });
  }

  async matches(detail: ComplaintDetail): Promise<boolean> {
    const current = this.read();
    return current.kind === "pending" && current.marker.fingerprint === await fingerprint({
      ...detail.complaint, body: detail.body,
    }, detail.attachments.length);
  }

  // The owner must inspect a matching, currently authorized detail and explicitly
  // confirm receipt. No "retry anyway" or automatic expiry/reset bypass is offered.
  async acknowledgeReceived(detail: ComplaintDetail, attemptId: string): Promise<void> {
    if (!this.locks) throw new Error(unavailableMessage);
    await this.locks.request(this.storageKey, { ifAvailable: true }, async (lock) => {
      if (!lock || !await this.matches(detail)) throw new Error(complaintPendingMessage);
      this.clear(attemptId);
    });
  }
}

export function browserComplaintRetryGuard(actorId: string): ComplaintRetryGuard {
  try { return new ComplaintRetryGuard(window.localStorage, actorId, navigator.locks); }
  catch { return new ComplaintRetryGuard(undefined, actorId, undefined); }
}
