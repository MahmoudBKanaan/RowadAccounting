import { useId, type ReactNode } from "react";
import { useDialogFocus } from "./useDialogFocus";
import "./fields.css";

type Props = { title: string; children: ReactNode; confirmLabel: string;
  onConfirm: () => void; onCancel: () => void; busy?: boolean;
  error?: string | null; destructive?: boolean; confirmDisabled?: boolean };

export function ConfirmationDialog({ title, children, confirmLabel, onConfirm,
  onCancel, busy = false, error, destructive = false, confirmDisabled = false }: Props) {
  const titleId = useId();
  const dialogRef = useDialogFocus<HTMLElement>(onCancel, busy);

  return <div className="confirmation-overlay" role="presentation">
    <section ref={dialogRef} className="confirmation-dialog" role="dialog" aria-modal="true"
      aria-labelledby={titleId} tabIndex={-1}>
      <h2 id={titleId}>{title}</h2>
      <div className="confirmation-dialog__body">{children}</div>
      {error && <p className="field__error" role="alert">{error}</p>}
      <div className="confirmation-dialog__actions">
        <button type="button" disabled={busy} onClick={onCancel}>إلغاء</button>
        <button type="button" className={destructive ? "confirmation-dialog__danger" : undefined}
          disabled={busy || confirmDisabled} onClick={onConfirm}>{busy ? "جارٍ التنفيذ…" : confirmLabel}</button>
      </div>
    </section>
  </div>;
}
