import { ApiError, apiRequest } from "./client.ts";
import { connectionState, mutationAvailable } from "./connection.ts";

/** A bigint version is transported as decimal text; JavaScript must not round it. */
export function versionHeader(version: string | number): string {
  const text = String(version);
  if (!/^(0|[1-9][0-9]{0,18})$/.test(text)
      || (typeof version === "number" && !Number.isSafeInteger(version))
      || BigInt(text) > 9223372036854775807n) {
    throw new Error("نسخة السجل غير صالحة. حدّث البيانات قبل المتابعة.");
  }
  return `"${text}"`;
}

/** A transport/server loss after a mutation is not proof of failure. */
export function uncertainMutationFailure(error: unknown): boolean {
  return error instanceof TypeError || error instanceof SyntaxError
    || (error instanceof ApiError && error.status >= 500
      && error.detail.code !== "LOCAL_MAINTENANCE");
}

const IDEMPOTENT_OPERATIONS = ["orders.create", "invoices.issue", "payments.confirm",
  "refunds.confirm", "tasks.create", "tasks.start", "tasks.complete", "tasks.fail",
  "reports.export"] as const;
export type IdempotentOperation = typeof IDEMPOTENT_OPERATIONS[number];

export type CommandSpec = {
  path: string;
  method: "POST" | "PUT" | "PATCH" | "DELETE";
  operation: IdempotentOperation;
  body?: unknown;
  version?: string | number;
};

export type CommandState<T> =
  | { kind: "ready"; key: string }
  | { kind: "sending"; key: string }
  | { kind: "unsubmitted"; key: string; message: string }
  | { kind: "uncertain"; key: string; message: string }
  | { kind: "conflict"; key: string; message: string }
  | { kind: "rejected"; key: string; message: string; fieldErrors?: Record<string, string> }
  | { kind: "confirmed"; key: string; result: T };

const pending = new Map<string, CommandIntent<unknown>>();

/** Recover an explicit command in this signed-in tab after a component remount. */
export function findCommand<T>(intentId: string): CommandIntent<T> | null {
  return pending.get(intentId) as CommandIntent<T> | undefined ?? null;
}

export function unresolvedCommands<T>(operation: IdempotentOperation):
    { id: string; intent: CommandIntent<T> }[] {
  return [...pending].filter(([, intent]) => intent.operation === operation
    && ["sending", "uncertain"].includes(intent.state.kind))
    .map(([id, intent]) => ({ id, intent: intent as CommandIntent<T> }));
}

/** Editing a command that never reached the server cannot discard an ambiguous write. */
export function discardUnsubmittedCommand(intentId: string): void {
  const intent = pending.get(intentId);
  if (intent && !["ready", "unsubmitted"].includes(intent.state.kind)) {
    throw new Error("نتيجة الطلب السابق غير محسومة بعد.");
  }
  pending.delete(intentId);
}

/** Resume dispatched ambiguity; never let an unsent payment draft override a new amount. */
export function preparePaymentCommand<T>(orderId: string, body?: { amount: string }): CommandIntent<T> {
  const id = `payment:${orderId}`;
  const existing = findCommand<T>(id);
  const spec: CommandSpec = { operation: "payments.confirm",
    path: `/api/v1/orders/${encodeURIComponent(orderId)}/payment`, method: "POST", body };
  if (existing && ["sending", "uncertain"].includes(existing.state.kind)) return existing;
  if (existing && ["ready", "unsubmitted"].includes(existing.state.kind)) {
    if (existing.matches(spec)) return existing;
    discardUnsubmittedCommand(id);
  } else if (existing) finishCommand(id);
  return prepareCommand<T>(id, spec);
}

/** In-memory only: no offline queue, customer payload in browser storage or automatic replay. */
export class CommandIntent<T> {
  readonly key: string;
  readonly operation: string;
  private readonly path: string;
  private readonly method: CommandSpec["method"];
  private readonly payload: string | undefined;
  private readonly version: string | undefined;
  private readonly signature: string;
  private current: CommandState<T>;

  constructor(spec: CommandSpec) {
    if (!IDEMPOTENT_OPERATIONS.includes(spec.operation)) {
      throw new Error("نوع الأمر غير صالح.");
    }
    this.key = crypto.randomUUID();
    this.operation = spec.operation;
    this.path = spec.path;
    this.method = spec.method;
    this.payload = spec.body === undefined ? undefined : JSON.stringify(spec.body);
    this.version = spec.version === undefined ? undefined : versionHeader(spec.version);
    this.signature = JSON.stringify([spec.path, spec.method, spec.operation,
      this.payload, this.version]);
    this.current = { kind: "ready", key: this.key };
  }

  get state(): CommandState<T> { return this.current; }
  matches(spec: CommandSpec): boolean {
    return this.signature === JSON.stringify([spec.path, spec.method, spec.operation,
      spec.body === undefined ? undefined : JSON.stringify(spec.body),
      spec.version === undefined ? undefined : versionHeader(spec.version)]);
  }

  /** First submission; a second click cannot create or silently replay a command. */
  submit(): Promise<CommandState<T>> {
    if (!["ready", "unsubmitted"].includes(this.current.kind)) return Promise.resolve(this.current);
    return this.send();
  }

  /** Explicit same-key, same-body reconciliation after an uncertain response. */
  reconcile(): Promise<CommandState<T>> {
    if (this.current.kind !== "uncertain") return Promise.resolve(this.current);
    return this.send();
  }

  private async send(): Promise<CommandState<T>> {
    if (!mutationAvailable()) {
      if (this.current.kind !== "uncertain") {
        this.current = { kind: "unsubmitted", key: this.key,
          message: connectionState() === "maintenance"
            ? "النظام في وضع الصيانة. لم يُرسل الطلب؛ النص غير المحفوظ باقٍ في هذه الصفحة."
            : "الاتصال بالخادم المحلي غير متاح. لم يُرسل الطلب؛ النص غير المحفوظ باقٍ في هذه الصفحة." };
      }
      return this.current;
    }
    const reconciling = this.current.kind === "uncertain";
    this.current = { kind: "sending", key: this.key };
    let dispatched = false;
    try {
      const headers = new Headers({ "Idempotency-Key": this.key });
      if (this.payload !== undefined) headers.set("Content-Type", "application/json");
      if (this.version) headers.set("If-Match", this.version);
      const result = await apiRequest<T>(this.path, { method: this.method, headers,
        body: this.payload, onDispatch: () => { dispatched = true; } });
      this.current = { kind: "confirmed", key: this.key, result };
    } catch (error) {
      const api = error instanceof ApiError ? error : null;
      if (!dispatched && !reconciling) {
        this.current = { kind: "unsubmitted", key: this.key,
          message: "لم يُرسل الطلب إلى الخادم. تحقق من الاتصال وحاول عند عودته." };
      } else if (api?.status === 409 && api.detail.code !== "COMMAND_IN_PROGRESS") {
        this.current = { kind: "conflict", key: this.key,
          message: `${api.message} حدّث السجل قبل إنشاء نية جديدة.` };
      } else if (api && api.status < 500 && api.detail.code !== "COMMAND_IN_PROGRESS") {
        this.current = { kind: "rejected", key: this.key, message: api.message,
          fieldErrors: api.detail.fieldErrors };
      } else if (api?.detail.code === "LOCAL_MAINTENANCE" && !reconciling) {
        this.current = { kind: "unsubmitted", key: this.key, message: api.message };
      } else {
        this.current = { kind: "uncertain", key: this.key,
          message: "أُرسل الطلب لكن نتيجته غير مؤكدة. لا تنشئ طلباً جديداً؛ تحقق من النتيجة بالمفتاح نفسه عند عودة الاتصال." };
      }
    }
    return this.current;
  }
}

/** A screen-scoped name survives route changes in this tab, but not logout/reload. */
export function prepareCommand<T>(intentId: string, spec: CommandSpec): CommandIntent<T> {
  const existing = pending.get(intentId) as CommandIntent<T> | undefined;
  if (existing) {
    if (!existing.matches(spec)) throw new Error(
      "تغيّرت بيانات الطلب السابق. تحقق من نتيجته قبل بدء طلب جديد.");
    return existing;
  }
  const intent = new CommandIntent<T>(spec);
  pending.set(intentId, intent as CommandIntent<unknown>);
  return intent;
}

/** No uncertain intent is discarded without reconciliation. */
export function finishCommand(intentId: string): void {
  const intent = pending.get(intentId);
  if (intent && ["ready", "unsubmitted", "sending", "uncertain"].includes(intent.state.kind)) {
    throw new Error("نتيجة الطلب السابق غير محسومة بعد.");
  }
  pending.delete(intentId);
}

export function clearCommandIntents(): void { pending.clear(); }
