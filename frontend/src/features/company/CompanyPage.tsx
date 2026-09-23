import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { ApiError } from "../../shared/api/client";
import { LtrValue } from "../../shared/format/identifiers";
import { CompanySettingsEditor } from "../admin/company/CompanySettingsEditor";
import { CompanyLogoEditor } from "./CompanyLogoEditor";
import { getCompanySettings } from "./companyApi";
import "./company.css";

export function CompanyPage() {
  const { me } = useSession();
  const company = useQuery({ queryKey: ["company-settings", me?.id],
    queryFn: ({ signal }) => getCompanySettings(signal), enabled: Boolean(me), retry: false });
  return <section className="company-page" aria-labelledby="company-title">
    <p className="eyebrow">الإدارة المحلية</p><h1 id="company-title">إعدادات الشركة</h1>
    {company.isPending && <p role="status">جارٍ التحقق من إعدادات الشركة…</p>}
    {company.isError && <div className="company-blocked" role="alert">
      <strong>إعدادات الشركة غير متاحة حالياً</strong>
      <p>{company.error instanceof ApiError && company.error.status === 403
        ? "بانتظار قرار مالك المشروع بشأن تفويض إدارة الإعدادات. لم يتغير الشعار أو أي بيان للشركة."
        : company.error instanceof Error ? company.error.message : "تعذر تحميل الإعدادات."}</p>
      <button type="button" onClick={() => { void company.refetch(); }}>إعادة التحقق</button>
    </div>}
    {company.data && <>
      <div className="company-details">
        <h2>البيانات الحالية</h2>
        <dl><div><dt>الاسم</dt><dd>{company.data.legalName}</dd></div>
          <div><dt>السجل التجاري</dt><dd><LtrValue>{company.data.commercialRegistration}</LtrValue></dd></div>
          <div><dt>التسجيل الضريبي</dt><dd><LtrValue>{company.data.vatRegistration}</LtrValue></dd></div>
          <div><dt>العنوان</dt><dd>{company.data.address}</dd></div></dl>
        <p>أي تعديل معتمد سيؤثر في المستندات التي تُصدر لاحقاً فقط.</p>
      </div>
      <CompanySettingsEditor settings={company.data} />
      <CompanyLogoEditor settings={company.data} />
    </>}
  </section>;
}
