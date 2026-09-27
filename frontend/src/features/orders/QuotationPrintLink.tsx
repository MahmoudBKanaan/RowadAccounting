/** A quotation is generated from the current saved order without issuing a document. */
export function QuotationPrintLink({ orderId }: { orderId: string }) {
  return <div className="document-print-link"><a href={`/api/v1/orders/${encodeURIComponent(orderId)}/quotation/pdf`}
    target="_blank" rel="noopener noreferrer">طباعة عرض السعر</a>
    <p>يفتح ملف PDF؛ استخدم أمر الطباعة في المتصفح. الطباعة لا تؤكد السداد.</p></div>;
}
