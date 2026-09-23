import "./components.css";

export function ConflictNotice({ message, onRefresh }: { message: string;
  onRefresh: () => void }) {
  return <div className="conflict-notice" role="alert">
    <strong>تغيرت البيانات</strong><span>{message}</span>
    <button type="button" onClick={onRefresh}>تحديث البيانات</button>
  </div>;
}
