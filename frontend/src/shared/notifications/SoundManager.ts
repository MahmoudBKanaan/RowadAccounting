import type { Me } from "../api/client";
import type { EventNotice } from "../events/eventQueryPolicy";

type SoundKind = "newTask" | "completed" | "failed";
const sources: Record<SoundKind, string> = {
  // Version the URLs so browsers discard the earlier cached HTML fallback
  // that was served when the WAV files did not exist yet.
  newTask: "/assets/sounds/task-new.wav?v=3e4cbb81",
  completed: "/assets/sounds/task-completed.wav?v=f699e156",
  failed: "/assets/sounds/task-failed.wav?v=0803ef7c",
};

export type SoundState = { active: boolean; financialEnabled: boolean; message: string };
export type TaskCreatorLookup = (taskId: string) => Promise<string | null>;
type AudioFactory = (source: string) => HTMLAudioElement;

/** Tab-local, explicitly activated audio; SSE data alone never proves ownership. */
export class SoundManager {
  private identity: Me | null = null;
  private state: SoundState = { active: false, financialEnabled: false, message: "" };
  private readonly listeners = new Set<() => void>();
  private readonly audio = new Map<SoundKind, HTMLAudioElement>();
  private readonly seenEventIds = new Set<number>();
  private readonly seenSignals = new Set<string>();
  private readonly makeAudio: AudioFactory;
  private playing: HTMLAudioElement | null = null;
  private generation = 0;

  constructor(makeAudio: AudioFactory = (source) => new Audio(source)) {
    this.makeAudio = makeAudio;
  }

  snapshot(): SoundState { return this.state; }
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  }

  setIdentity(me: Me | null): void {
    if (this.identity?.id !== me?.id) this.reset();
    this.identity = me;
  }

  reset(): void {
    this.generation += 1;
    this.playing?.pause();
    this.playing = null;
    for (const sound of this.audio.values()) sound.pause();
    this.audio.clear();
    this.seenEventIds.clear();
    this.seenSignals.clear();
    this.identity = null;
    this.update({ active: false, financialEnabled: false, message: "" });
  }

  async activate(): Promise<boolean> {
    if (!this.identity) return false;
    // The button click supplies the browser's required user gesture. Using
    // the same local audio objects later also works in stricter browsers.
    const played = await this.play("newTask");
    if (played) this.update({ ...this.state, active: true,
      message: "فُعّلت التنبيهات الصوتية في هذه الصفحة." });
    return played;
  }

  async testSound(): Promise<boolean> {
    if (!this.identity) return false;
    const played = await this.play("newTask");
    if (played) this.update({ ...this.state, message: "تم تشغيل صوت التجربة." });
    return played;
  }

  setFinancialEnabled(enabled: boolean): void {
    const permitted = this.identity?.permissions.includes("payments.confirm")
      || this.identity?.permissions.includes("refunds.confirm");
    this.update({ ...this.state, financialEnabled: Boolean(enabled && permitted) });
  }

  summarizeBacklog(): void {
    if (!this.identity) return;
    this.update({ ...this.state,
      message: "وصلت تنبيهات أثناء انقطاع الاتصال؛ تم تحديث القوائم دون تكرار الأصوات." });
  }

  async handleNotice(notice: EventNotice, replayed: boolean,
      lookupCreator: TaskCreatorLookup, activeOrderId: string | null): Promise<void> {
    const me = this.identity;
    if (!me || !Number.isSafeInteger(notice.eventId) || this.seenEventIds.has(notice.eventId)) return;
    this.remember(this.seenEventIds, notice.eventId);
    const signal = `${notice.type}:${notice.entityId}`;
    if (this.seenSignals.has(signal)) return;
    this.remember(this.seenSignals, signal);
    if (replayed || !this.state.active) return;
    const generation = this.generation;
    if (notice.type === "TASK_CREATED" && me.permissions.includes("tasks.start")
        && me.permissions.includes("tasks.read.all")) {
      await this.play("newTask");
      return;
    }
    if ((notice.type === "TASK_COMPLETED" || notice.type === "TASK_FAILED")
        && (me.permissions.includes("tasks.read.own")
          || me.permissions.includes("tasks.read.all"))) {
      try {
        const creator = await lookupCreator(notice.entityId);
        if (generation === this.generation && this.identity?.id === me.id && creator === me.id) {
          await this.play(notice.type === "TASK_COMPLETED" ? "completed" : "failed");
        }
      } catch { /* A changed grant or deleted task must remain silent. */ }
      return;
    }
    if ((notice.type === "ORDER_PAID" || notice.type === "ORDER_REFUNDED")
        && this.state.financialEnabled && activeOrderId === notice.entityId
        && me.permissions.includes("orders.read.all")) {
      await this.play(notice.type === "ORDER_PAID" ? "completed" : "failed");
    }
  }

  private sound(kind: SoundKind): HTMLAudioElement {
    let audio = this.audio.get(kind);
    if (!audio) {
      audio = this.makeAudio(sources[kind]);
      audio.preload = "auto";
      this.audio.set(kind, audio);
    }
    return audio;
  }

  private async play(kind: SoundKind): Promise<boolean> {
    try {
      const audio = this.sound(kind);
      this.playing?.pause();
      this.playing = audio;
      audio.currentTime = 0;
      await audio.play();
      return true;
    } catch (error) {
      const reason = error instanceof DOMException ? error.name : "";
      const message = reason === "NotAllowedError"
        ? "حظر المتصفح تشغيل الصوت لهذا الموقع. اسمح بالصوت في إعدادات الموقع ثم حاول التفعيل مرة أخرى."
        : reason === "NotSupportedError" || this.playing?.error?.code === 4
          ? "ملف صوت التنبيه غير متاح أو لا يستطيع المتصفح قراءته. حدّث الصفحة ثم حاول مرة أخرى."
          : "تعذر تشغيل الصوت. حدّث الصفحة ثم حاول مرة أخرى؛ إذا استمر الخلل، راجع إعدادات الصوت في المتصفح.";
      this.update({ ...this.state, active: false,
        message });
      return false;
    }
  }

  private remember<T>(set: Set<T>, value: T): void {
    set.add(value);
    if (set.size > 512) set.delete(set.values().next().value as T);
  }

  private update(state: SoundState): void {
    this.state = state;
    for (const listener of this.listeners) listener();
  }
}

export const soundManager = new SoundManager();
