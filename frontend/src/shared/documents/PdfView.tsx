/** Opens an existing, authenticated PDF; printing is the browser's normal action. */
export function PdfView({ kind, documentId }: {
  kind: "invoices" | "receipts"; documentId: string;
}) {
  const invoice = kind === "invoices";
  return <p><a href={`/api/v1/${kind}/${encodeURIComponent(documentId)}/pdf`}
    target="_blank" rel="noopener noreferrer">
    {invoice ? "طباعة الفاتورة" : "طباعة سند القبض"}</a>
    {" "}— يفتح ملف PDF المحفوظ؛ استخدم أمر الطباعة في المتصفح.</p>;
}
