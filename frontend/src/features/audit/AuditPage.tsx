import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { listAudit, type AuditFilters, type AuditRow } from "./auditApi";
import "./audit.css";

const initial: AuditFilters = { page: 0, size: 25, search: "", actorId: "",
  method: "", outcome: "", from: "", to: "" };
const outcomeAr: Record<AuditRow["outcome"], string> = {
  SUCCESS: "نجاح", DENIED: "مرفوض", FAILED: "فشل", PENDING: "نتيجة غير مسجلة",
};
const activityAr: Record<AuditRow["activity"], string> = {
  HUMAN: "تفاعل مباشر", BACKGROUND: "طلب تلقائي", UNSPECIFIED: "غير محدد",
};

function AuditIcon({ kind }: { kind: "audit" | "refresh" | "filter" | "chevron" }) {
  const paths = {
    audit: <><rect x="5" y="4" width="14" height="17" rx="3" /><path d="M9 4V2h6v2M9 9h6M9 13h6M9 17h3" /></>,
    refresh: <><path d="M20 7v5h-5M4 17v-5h5" /><path d="M6.4 9A7 7 0 0 1 19 12M5 12a7 7 0 0 0 12.6 3" /></>,
    filter: <><path d="M4 7h16M7 12h10M10 17h4" /><circle cx="8" cy="7" r="2" /><circle cx="15" cy="12" r="2" /></>,
    chevron: <path d="m9 5 7 7-7 7" />,
  };
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8"
    strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{paths[kind]}</svg>;
}

export function AuditPage() {
  const { me } = useSession();
  const [draft, setDraft] = useState<AuditFilters>(initial);
  const [filters, setFilters] = useState<AuditFilters>(initial);
  const query = useQuery({ queryKey: ["admin-audit", me?.id, filters],
    queryFn: ({ signal }) => listAudit(filters, signal),
    enabled: Boolean(me?.protectedManager && me.permissions.includes("audit.read")), retry: false });
  const total = query.data?.totalElements ?? 0;
  const lastPage = Math.max(0, Math.ceil(total / filters.size) - 1);
  return <section className="audit-page" aria-labelledby="audit-title" aria-busy={query.isFetching}>
    <header className="audit-page__heading">
      <div className="audit-page__identity"><span className="audit-page__icon"><AuditIcon kind="audit" /></span>
        <div><p className="audit-page__eyebrow">إدارة النظام</p><h1 id="audit-title">سجل الإجراءات</h1>
          <p className="audit-page__description">متابعة نشاط المستخدمين ونتائج الإجراءات، مع تفاصيل الاتصال والتوقيت لكل طلب.</p>
        </div>
      </div><button className="audit-button audit-button--primary" type="button"
        onClick={() => void query.refetch()} disabled={query.isFetching}>
        <AuditIcon kind="refresh" />تحديث السجل</button>
    </header>
    <form className="audit-filters audit-panel" aria-labelledby="audit-filters-title" onSubmit={(event) => {
      event.preventDefault(); setFilters({ ...draft, page: 0 });
    }}>
      <div className="audit-panel__heading"><h2 id="audit-filters-title"><AuditIcon kind="filter" />تصفية السجل</h2>
        <span className="audit-page__access">خاص بمدير النظام</span></div>
      <div className="audit-filters__grid">
      <label>بحث في المسار أو اسم المستخدم
        <input value={draft.search} dir="auto" maxLength={100} placeholder="ابحث عن مستخدم أو مسار…" onChange={(event) =>
          setDraft({ ...draft, search: event.target.value })} /></label>
      <label>معرّف المستخدم
        <input value={draft.actorId} dir="ltr" placeholder="معرّف المستخدم الكامل" onChange={(event) =>
          setDraft({ ...draft, actorId: event.target.value })} /></label>
      <label>الإجراء
        <select value={draft.method} onChange={(event) => setDraft({ ...draft, method: event.target.value })}>
          <option value="">الكل</option>{["GET", "POST", "PUT", "PATCH", "DELETE"].map((value) =>
            <option key={value} value={value}>{value}</option>)}</select></label>
      <label>النتيجة
        <select value={draft.outcome} onChange={(event) => setDraft({ ...draft, outcome: event.target.value })}>
          <option value="">الكل</option>{Object.entries(outcomeAr).map(([value, label]) =>
            <option key={value} value={value}>{label}</option>)}</select></label>
      <label>من تاريخ الرياض
        <input type="date" value={draft.from} onChange={(event) => setDraft({ ...draft, from: event.target.value })} /></label>
      <label>إلى تاريخ الرياض
        <input type="date" value={draft.to} onChange={(event) => setDraft({ ...draft, to: event.target.value })} /></label>
      </div>
      <div className="audit-filters__actions"><button className="audit-button audit-button--primary" type="submit">تطبيق</button>
        <button className="audit-button" type="button" onClick={() => { setDraft(initial); setFilters(initial); }}>مسح</button></div>
    </form>
    {query.isPending && <p className="audit-message audit-panel" role="status">جارٍ تحميل سجل الإجراءات…</p>}
    {query.isError && <p className="audit-message audit-message--error audit-panel" role="alert">تعذر قراءة سجل الإجراءات. تحقق من المرشحات وحاول مجدداً.</p>}
    {query.data && <section className="audit-results audit-panel" aria-labelledby="audit-results-title">
      <div className="audit-panel__heading audit-results__heading"><div>
        <h2 id="audit-results-title">الإجراءات المسجلة</h2>
        <p>الأحدث أولاً · قد تبقى النتيجة غير مسجلة أثناء الطلب أو إذا انقطع التنفيذ.</p>
      </div><span className="audit-results__count">{new Intl.NumberFormat("ar-SA").format(total)} سجل مطابق</span></div>
      <div className="audit-table-wrap"><table className="audit-table">
        <caption className="visually-hidden">إجراءات المستخدمين، {total} سجل مطابق</caption>
        <thead><tr><th scope="col">الوقت</th><th scope="col">المستخدم</th><th scope="col">الإجراء والمسار</th>
          <th scope="col">النتيجة</th><th scope="col">تفاصيل</th></tr></thead>
        <tbody>{query.data.items.map((row) => <tr key={row.id}>
          <td data-label="الوقت"><time dateTime={row.occurredAt}>{formatRiyadhDateTime(row.occurredAt)}</time></td>
          <td data-label="المستخدم"><bdi className="audit-table__actor">{row.actorUsername ?? row.attemptedUsername ?? "غير مسجل"}</bdi></td>
          <td data-label="الإجراء والمسار"><div className="audit-table__request"><strong className="audit-method" dir="ltr">{row.method}</strong>
            <span dir="ltr">{row.requestPath}</span></div></td>
          <td data-label="النتيجة"><div className="audit-table__outcome"><span className={`audit-outcome audit-outcome--${row.outcome.toLowerCase()}`}>
            <span className="audit-outcome__dot" aria-hidden="true" />{outcomeAr[row.outcome]}</span>
            {row.httpStatus != null && <small dir="ltr">HTTP {row.httpStatus}</small>}</div></td>
          <td data-label="تفاصيل"><details className="audit-details"><summary>عرض التفاصيل<AuditIcon kind="chevron" /></summary><dl>
            <dt>معرّف السجل</dt><dd dir="ltr">{row.id}</dd>
            <dt>معرّف الطلب</dt><dd dir="ltr">{row.requestId}</dd>
            <dt>معرّف المستخدم</dt><dd dir="ltr">{row.actorUserId ?? "—"}</dd>
            <dt>اسم تسجيل الدخول المقدم</dt><dd dir="ltr">{row.attemptedUsername ?? "—"}</dd>
            <dt>المسار المعتمد</dt><dd dir="ltr">{row.routePattern ?? "—"}</dd>
            <dt>وقت النتيجة</dt><dd>{row.completedAt ? formatRiyadhDateTime(row.completedAt) : "—"}</dd>
            <dt>عنوان الاتصال</dt><dd dir="ltr">{row.sourceIp}</dd>
            <dt>نوع الطلب</dt><dd>{activityAr[row.activity]}</dd>
            <dt>المدة</dt><dd>{row.durationMs == null ? "—" : `${row.durationMs} مللي ثانية`}</dd>
            <dt>المتصفح</dt><dd dir="ltr">{row.userAgent ?? "—"}</dd>
          </dl></details></td>
        </tr>)}</tbody></table></div>
      {query.data.items.length === 0 && <div className="audit-empty"><AuditIcon kind="audit" />
        <p>لا توجد إجراءات مطابقة.</p><span>جرّب تغيير المرشحات أو مسحها.</span></div>}
      <nav className="audit-pagination" aria-label="صفحات سجل الإجراءات">
        <button type="button" disabled={filters.page === 0} onClick={() =>
          setFilters({ ...filters, page: filters.page - 1 })}>السابق</button>
        <span>صفحة {filters.page + 1} من {lastPage + 1}</span>
        <button type="button" disabled={filters.page >= lastPage} onClick={() =>
          setFilters({ ...filters, page: filters.page + 1 })}>التالي</button>
      </nav>
    </section>}
  </section>;
}
