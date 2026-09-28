import { Link } from "react-router";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { SarAmount } from "../../shared/format/identifiers";
import type { ReportField, ReportKey } from "./reportsApi";

const statuses: Record<string, string> = {
  PENDING_PAYMENT: "بانتظار السداد", PARTIALLY_PAID: "مدفوع جزئياً", PAID: "مدفوع", REFUNDED: "مسترد",
  CREATED: "جديدة", IN_PROGRESS: "قيد التنفيذ", COMPLETED: "مكتملة", FAILED: "فاشلة",
  PAYMENT: "سداد", REFUND: "استرداد",
};
const moneyKey = /^(net|vat|gross|signedGross|discount|paidTotal|currentlyPaid|.*(?:Value|Balance|Collections|Outflow|Net|Vat|Gross))$/;
const dateKey = /(?:At)$/;

function cell(type: ReportKey, key: string, row: Record<string, unknown>) {
  const raw = row[key];
  if (key === "source") return String(row.label ?? raw ?? "—");
  if (key === "status" && row.label) return String(row.label);
  if (raw === null || raw === undefined || raw === "") return "—";
  if (key === "issued") return raw === true ? "صدرت" : "لم تصدر";
  if (key === "eventType" || key === "status") return statuses[String(raw)] ?? String(raw);
  if (key === "number" && row.id && type === "order-register")
    return <Link to={`/orders/${row.id}`}>{String(raw)}</Link>;
  if (key === "orderNumber" && row.orderId)
    return <Link to={`/orders/${row.orderId}`}>{String(raw)}</Link>;
  if (key === "taskNumber" && row.id)
    return <Link to={`/tasks/${row.id}`}>{String(raw)}</Link>;
  if (dateKey.test(key) && typeof raw === "string") return formatRiyadhDateTime(raw);
  if (moneyKey.test(key)) return <SarAmount value={String(raw)} />;
  return String(raw);
}

export function ReportTable({ type, columns, rows }: { type: ReportKey;
  columns: ReportField[]; rows: Record<string, unknown>[] }) {
  const visible = type === "payment-refund-activity"
    ? [...columns, { key: "signedGross", label: "أثر الحركة" }]
    : type === "internal-vat" ? [{ key: "source", label: "مصدر القيمة" },
      { key: "count", label: "عدد السجلات" }, ...columns.filter((field) => field.key !== "source")]
      : columns;
  return <div className="table-wrap"><table>
    <thead><tr>{visible.map((column) => <th key={column.key} scope="col">{column.label}</th>)}</tr></thead>
    <tbody>{rows.map((row, index) => <tr key={String(row.id ?? row.itemId ?? row.creatorId
      ?? row.technicianId ?? row.source ?? row.status ?? index) + ":" + index}>
      {visible.map((column) => <td key={column.key}>{cell(type, column.key, row)}</td>)}
    </tr>)}</tbody>
  </table></div>;
}
