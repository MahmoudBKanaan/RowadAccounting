/** Same-origin session API. CSRF is held only in this tab's memory. */
import { connectionState, reportApiResponse, reportIdentityAvailability,
  reportNetworkFailure, resetConnectionState } from "./connection.ts";
export type ApiErrorBody = {
  code: string;
  message: string;
  fieldErrors: Record<string, string>;
  requestId: string;
};

export class ApiError extends Error {
  readonly status: number;
  readonly detail: ApiErrorBody;

  constructor(status: number, detail: ApiErrorBody) {
    super(detail.message);
    this.status = status;
    this.detail = detail;
  }
}

export type ApiRequestOptions = RequestInit & {
  activity?: "human" | "background";
  onDispatch?: () => void;
  responseType?: "json" | "blob";
};

let csrfToken: string | null = null;
let pendingCsrf: Promise<string> | null = null;
let unauthorizedHandler: (() => void) | null = null;
let sessionEpoch = 0;

export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler;
}

function requireApiPath(path: string): void {
  if (!path.startsWith("/api/v1/") || path.includes("\\") || path.includes("//")) {
    throw new Error("مسار واجهة البرمجة غير صالح.");
  }
}

export function clearSessionClientState(): void {
  sessionEpoch += 1;
  csrfToken = null;
  pendingCsrf = null;
  resetConnectionState();
}

export async function getCsrfToken(refresh = false): Promise<string> {
  if (refresh) csrfToken = null;
  if (!refresh && csrfToken) return csrfToken;
  if (!refresh && pendingCsrf) return pendingCsrf;
  const startedEpoch = sessionEpoch;
  const request = fetch("/api/v1/auth/csrf", {
    method: "GET",
    credentials: "same-origin",
    cache: "no-store",
    headers: { "X-Rowad-Activity": "background" },
  }).then(async (response) => {
    if (!response.ok) {
      const failure = await responseError(response);
      reportApiResponse(response.status, failure.detail.code);
      throw failure;
    }
    reportApiResponse(response.status);
    const body = await response.json() as { headerName: string; token: string };
    if (body.headerName !== "X-CSRF-TOKEN" || !body.token) {
      throw new Error("تعذر الحصول على رمز الحماية.");
    }
    if (startedEpoch === sessionEpoch) csrfToken = body.token;
    return body.token;
  }).catch((error: unknown) => {
    if (error instanceof TypeError) reportNetworkFailure();
    throw error;
  });
  pendingCsrf = request;
  try { return await request; }
  finally { if (pendingCsrf === request) pendingCsrf = null; }
}

async function responseError(response: Response): Promise<ApiError> {
  let detail: ApiErrorBody = {
    code: "HTTP_ERROR",
    message: "تعذر إكمال الطلب. حاول مرة أخرى.",
    fieldErrors: {},
    requestId: "",
  };
  try { detail = await response.json() as ApiErrorBody; }
  catch { /* Keep the Arabic fallback without exposing server text. */ }
  return new ApiError(response.status, detail);
}

export async function apiRequest<T>(path: string, options: ApiRequestOptions = {}): Promise<T> {
  requireApiPath(path);
  const startedEpoch = sessionEpoch;
  const { activity = "human", onDispatch, responseType = "json", ...init } = options;
  const method = (init.method ?? "GET").toUpperCase();
  const mutation = !["GET", "HEAD", "OPTIONS"].includes(method);
  if (mutation && connectionState() === "offline") {
    throw new Error("الاتصال بالخادم المحلي غير متاح. لم يُرسل الطلب.");
  }
  if (mutation && connectionState() === "maintenance"
      && !["/api/v1/auth/login", "/api/v1/auth/logout"].includes(path)) {
    throw new Error("النظام في وضع الصيانة للقراءة فقط. لم يُرسل الطلب.");
  }
  const send = async (): Promise<Response> => {
    const headers = new Headers(init.headers);
    headers.set("X-Rowad-Activity", activity);
    if (mutation) headers.set("X-CSRF-TOKEN", await getCsrfToken());
    onDispatch?.();
    try {
      return await fetch(path, { ...init, method, headers, credentials: "same-origin", cache: "no-store" });
    } catch (error) {
      if (!(error instanceof DOMException && error.name === "AbortError")) reportNetworkFailure();
      throw error;
    }
  };
  let response = await send();
  if (mutation && response.status === 403) {
    const failure = await responseError(response);
    if (failure.detail.code === "CSRF_INVALID") {
      await getCsrfToken(true);
      response = await send();
    } else throw failure;
  }
  if (!response.ok) {
    const failure = await responseError(response);
    reportApiResponse(response.status, failure.detail.code);
    if (response.status === 401 && startedEpoch === sessionEpoch) {
      clearSessionClientState();
      unauthorizedHandler?.();
    }
    throw failure;
  }
  reportApiResponse(response.status);
  if (response.status === 204) return undefined as T;
  if (responseType === "blob") return await response.blob() as T;
  const body = await response.json() as T;
  if (path === "/api/v1/auth/me" || path === "/api/v1/auth/login") {
    reportIdentityAvailability(Boolean((body as Me).maintenanceActive));
  }
  return body;
}

/** Multipart staging uses XHR solely for upload-byte progress; security matches apiRequest. */
export async function apiUpload<T>(path: string, file: File,
    onProgress: (sent: number, total: number) => void, signal: AbortSignal): Promise<T> {
  requireApiPath(path);
  if (connectionState() !== "online") {
    throw new Error("الاتصال بالخادم المحلي غير متاح أو النظام في وضع الصيانة. لم يُرسل الملف.");
  }
  const startedEpoch = sessionEpoch;
  const send = async (token: string): Promise<T> => new Promise<T>((resolve, reject) => {
    if (signal.aborted) { reject(new DOMException("Aborted", "AbortError")); return; }
    const xhr = new XMLHttpRequest();
    const abort = () => xhr.abort();
    xhr.open("POST", path);
    xhr.withCredentials = true;
    xhr.responseType = "text";
    xhr.setRequestHeader("X-CSRF-TOKEN", token);
    xhr.setRequestHeader("X-Rowad-Activity", "human");
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable) onProgress(event.loaded, event.total);
    };
    xhr.onerror = () => { cleanup(); reportNetworkFailure(); reject(new TypeError(
      "انقطع الاتصال. قد يكون الرفع المؤقت وصل، لكن المهمة لم تُحفظ. أعد الرفع عند عودة الاتصال؛ النسخة المؤقتة السابقة تنتهي تلقائياً.")); };
    xhr.onabort = () => { cleanup(); reject(new DOMException("Aborted", "AbortError")); };
    xhr.onload = () => {
      cleanup();
      if (xhr.status >= 200 && xhr.status < 300) {
        reportApiResponse(xhr.status);
        try { resolve(JSON.parse(xhr.responseText) as T); }
        catch { reject(new SyntaxError(
          "استجابة الرفع غير واضحة. لم تُحفظ المهمة؛ تحقّق من الاتصال قبل إعادة الرفع.")); }
        return;
      }
      let detail: ApiErrorBody = { code: "HTTP_ERROR",
        message: "تعذر رفع الملف. حاول مرة أخرى.", fieldErrors: {}, requestId: "" };
      try { detail = JSON.parse(xhr.responseText) as ApiErrorBody; }
      catch { /* Keep safe Arabic fallback. */ }
      reportApiResponse(xhr.status, detail.code);
      if (xhr.status === 401 && startedEpoch === sessionEpoch) {
        clearSessionClientState(); unauthorizedHandler?.();
      }
      reject(new ApiError(xhr.status, detail));
    };
    const cleanup = () => signal.removeEventListener("abort", abort);
    signal.addEventListener("abort", abort, { once: true });
    const body = new FormData();
    body.append("file", file, file.name);
    xhr.send(body);
  });
  try { return await send(await getCsrfToken()); }
  catch (failure) {
    if (failure instanceof ApiError && failure.status === 403
        && failure.detail.code === "CSRF_INVALID" && !signal.aborted) {
      return send(await getCsrfToken(true));
    }
    throw failure;
  }
}

export type Me = {
  id: string;
  username: string;
  displayName: string;
  mustChangePassword: boolean;
  protectedManager: boolean;
  permissions: string[];
  maintenanceActive: boolean;
};

export async function login(username: string, password: string): Promise<Me> {
  const result = await apiRequest<Me>("/api/v1/auth/login", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ username, password }),
  });
  clearSessionClientState();
  await getCsrfToken(); // new token after session-ID rotation
  reportIdentityAvailability(Boolean(result.maintenanceActive));
  return result;
}

export async function logout(): Promise<void> {
  try { await apiRequest<void>("/api/v1/auth/logout", { method: "POST" }); }
  finally { clearSessionClientState(); }
}

export async function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  await apiRequest<void>("/api/v1/auth/change-password", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ currentPassword, newPassword }),
  });
  clearSessionClientState(); // server revokes this session; a new login is required
}
