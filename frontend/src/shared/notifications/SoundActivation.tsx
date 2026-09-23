import { useSyncExternalStore } from "react";
import type { Me } from "../api/client";
import { ar } from "../i18n/ar";
import { soundManager } from "./SoundManager";

/** Sound is a per-tab choice after login, never a background autoplay promise. */
export function SoundActivation({ me }: { me: Me }) {
  const state = useSyncExternalStore((listener) => soundManager.subscribe(listener),
    () => soundManager.snapshot());
  const canHearFinancial = me.permissions.includes("orders.read.all")
    && (me.permissions.includes("payments.confirm")
      || me.permissions.includes("refunds.confirm"));

  return <div className="sound-activation" aria-label="التنبيهات الصوتية">
    <div className="sound-activation__controls">
      <button type="button" onClick={() => { void soundManager.activate(); }}
        aria-pressed={state.active}>{state.active ? "التنبيهات الصوتية مفعّلة"
          : ar.actions.activateSound}</button>
      <button type="button" onClick={() => { void soundManager.testSound(); }}>
        تجربة الصوت</button>
    </div>
    {canHearFinancial && state.active && <label className="sound-activation__option">
      <input type="checkbox" checked={state.financialEnabled}
        onChange={(event) => soundManager.setFinancialEnabled(event.target.checked)} />
      صوت لتغيّر السداد أو الاسترداد في الطلب المفتوح فقط
    </label>}
    {state.message && <p className="sound-activation__message" role="status">{state.message}</p>}
    <p className="sound-activation__hint">قد لا يُسمع الصوت إذا أُغلقت الصفحة أو أوقفها المتصفح أو كُتم الجهاز.</p>
  </div>;
}
