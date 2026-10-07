import { useSyncExternalStore } from "react";
import type { Me } from "../api/client";
import { ar } from "../i18n/ar";
import { soundManager } from "./SoundManager";

/** Technician and creator task alerts default on; financial sound remains opt-in. */
export function SoundActivation({ me }: { me: Me }) {
  const state = useSyncExternalStore((listener) => soundManager.subscribe(listener),
    () => soundManager.snapshot());
  const canHearFinancial = me.permissions.includes("orders.read.all")
    && (me.permissions.includes("payments.confirm")
      || me.permissions.includes("refunds.confirm"));
  const technician = me.permissions.includes("tasks.start")
    && me.permissions.includes("tasks.read.all");
  const canReadTasks = me.permissions.includes("tasks.read.own")
    || me.permissions.includes("tasks.read.all");

  return <section className="sound-activation" aria-labelledby="sound-activation-title">
    <div className="sound-activation__header">
      <div className="sound-activation__icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none"><path d="M4 9v6h4l5 4V5L8 9H4Z" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" />
          <path d="M17 9a4 4 0 0 1 0 6m2.5-9a8 8 0 0 1 0 12" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg>
      </div>
      <div className="sound-activation__heading">
        <h2 id="sound-activation-title">التنبيهات الصوتية</h2>
        <p>{technician ? "صوت المهمة الجديدة مفعّل لفني الطباعة، وصوت اكتمال المهمة أو فشلها لمنشئها."
          : canReadTasks ? "صوت اكتمال المهمة أو فشلها مفعّل تلقائياً لمنشئها."
            : "يمكنك تفعيل التنبيهات الصوتية لهذا الحساب."} مدة كل تنبيه ٦ ثوانٍ أثناء فتح التطبيق.</p>
      </div>
      <span className={`sound-activation__status${state.active ? " sound-activation__status--active" : ""}`}>
        {state.active ? "مفعّلة" : "متوقفة"}
      </span>
    </div>
    <div className="sound-activation__controls">
      <button type="button" className="sound-activation__toggle" onClick={() => {
        if (state.active) soundManager.deactivate();
        else void soundManager.activate();
      }}
        aria-pressed={state.active}>{state.active ? "إيقاف التنبيهات الصوتية"
          : ar.actions.activateSound}</button>
      <button type="button" className="sound-activation__test"
        onClick={() => { void soundManager.testSound(); }}>
        تجربة الصوت</button>
    </div>
    {canHearFinancial && state.active && <label className="sound-activation__option">
      <input type="checkbox" checked={state.financialEnabled}
        onChange={(event) => soundManager.setFinancialEnabled(event.target.checked)} />
      صوت لتغيّر السداد أو الاسترداد في الطلب المفتوح فقط
    </label>}
    {state.message && <p className={`sound-activation__message${state.message.startsWith("تعذر") ? " sound-activation__message--error" : ""}`}
      role="status">{state.message}</p>}
    <p className="sound-activation__hint">قد لا يُسمع الصوت إذا أُغلقت الصفحة أو أوقفها المتصفح أو كُتم الجهاز.</p>
  </section>;
}

/** Keep a recovery action near the queue if the browser blocks default task audio. */
export function TaskSoundStatus() {
  const state = useSyncExternalStore((listener) => soundManager.subscribe(listener),
    () => soundManager.snapshot());
  if (state.active) return null;
  return <div className="task-queue__sound-warning" role="status">
    <p>{state.message || "التنبيهات الصوتية للمهام متوقفة في هذه الصفحة."}</p>
    <button type="button" onClick={() => { void soundManager.activate(); }}>
      تفعيل صوت المهام
    </button>
  </div>;
}
