import { useId, type ReactNode } from "react";
import "./components.css";

export type ActionAvailability = { name: string; permitted: boolean; reason: string | null };

export function SummaryPanel({ title, items }: { title: string;
  items: readonly { label: string; value: ReactNode }[] }) {
  const id = useId();
  return <section className="detail-panel" aria-labelledby={id}>
    <h2 id={id}>{title}</h2><dl className="detail-panel__summary">
      {items.map((item) => <div key={item.label}><dt>{item.label}</dt>
        <dd>{item.value ?? "—"}</dd></div>)}
    </dl>
  </section>;
}

export function DetailPanel({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return <section className="detail-panel" aria-labelledby={id}>
    <h2 id={id}>{title}</h2>{children}</section>;
}

/** These hints come from the scoped detail API; command endpoints still enforce policy. */
export function ReadOnlyNotice({ decision }: { decision: ActionAvailability | null | undefined }) {
  if (decision?.permitted) return null;
  return <div className="read-only-notice" role="note">
    <span aria-hidden="true">🔒</span>
    <span>{decision?.reason || "هذا السجل للعرض فقط، ولا يمكن تعديله."}</span>
  </div>;
}

export function AvailableAction({ decision, children, onClick, destructive = false }:
  { decision: ActionAvailability | null | undefined; children: ReactNode;
    onClick: () => void; destructive?: boolean }) {
  const id = useId();
  const enabled = decision?.permitted === true;
  return <span className="available-action">
    <button type="button" className={destructive ? "available-action--danger" : undefined}
      disabled={!enabled} aria-describedby={!enabled ? id : undefined} onClick={onClick}>{children}</button>
    {!enabled && <small id={id}>{decision?.reason || "الإجراء غير متاح."}</small>}
  </span>;
}

export type AttachmentItem = { id: string; name: string; kind: string;
  sizeLabel: string; canDownload: boolean };

export function AttachmentList({ items, onDownload }: { items: readonly AttachmentItem[];
  onDownload: (id: string) => void }) {
  return <ul className="attachment-list" aria-label="المرفقات">
    {items.length === 0 && <li>لا توجد مرفقات.</li>}
    {items.map((item) => <li key={item.id}>
      <span className="attachment-list__file" dir="ltr"><span aria-hidden="true">📎</span>
        <bdi>{item.name}</bdi></span>
      <span>{item.kind} · {item.sizeLabel}</span>
      {item.canDownload
        ? <button type="button" onClick={() => onDownload(item.id)}
            aria-label={`تنزيل ${item.name}`}>تنزيل</button>
        : <span>التنزيل غير متاح</span>}
    </li>)}
  </ul>;
}
