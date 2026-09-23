import type { ReactNode } from "react";
import { useDialogFocus } from "./useDialogFocus";

export function ManagedDialog({ titleId, children, onEscape, busy = false,
  className = "users-dialog" }:
  { titleId: string; children: ReactNode; onEscape?: () => void;
    busy?: boolean; className?: string }) {
  const ref = useDialogFocus<HTMLElement>(onEscape, busy);
  return <div className="users-overlay" role="presentation">
    <section ref={ref} className={className} role="dialog" aria-modal="true"
      aria-labelledby={titleId} tabIndex={-1}>{children}</section>
  </div>;
}
