/** Opens an existing, authenticated PDF; printing is the browser's normal action. */
export function PdfView({ kind, documentId }: {
  kind: "invoices" | "receipts"; documentId: string;
}) {
  const invoice = kind === "invoices";
  return <div className="document-print-link"><a href={`/api/v1/${kind}/${encodeURIComponent(documentId)}/pdf`}
    target="_blank" rel="noopener noreferrer">
    {invoice ? "طباعة الفاتورة" : "طباعة الفاتورة الضريبية"}</a>
    <p>يفتح ملف PDF؛ استخدم أمر الطباعة في المتصفح. لا تغيّر الطباعة حالة الطلب أو السداد.</p></div>;
}
