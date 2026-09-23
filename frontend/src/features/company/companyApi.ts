import { apiRequest } from "../../shared/api/client.ts";
import { versionHeader } from "../../shared/api/commands.ts";

export type CompanySettings = {
  legalName: string;
  commercialRegistration: string;
  vatRegistration: string;
  address: string;
  phone: string | null;
  email: string | null;
  website: string | null;
  currency: "SAR";
  timeZone: "Asia/Riyadh";
  logoAssetId: string | null;
  logoVersion: number | null;
  version: number;
  updatedAt: string;
};

export type CompanySettingsInput = Pick<CompanySettings, "legalName" |
  "commercialRegistration" | "vatRegistration" | "address" | "phone" |
  "email" | "website">;

export type LogoVariant = "FULL_COLOR" | "MONOCHROME" | "MONOGRAM";
export type LogoAsset = {
  id: string;
  variant: LogoVariant;
  version: number;
  filename: string;
  checksumSha256: string;
  width: number;
  height: number;
  companySettingsVersion: number;
};

export function getCompanySettings(signal?: AbortSignal): Promise<CompanySettings> {
  return apiRequest<CompanySettings>("/api/v1/admin/company",
    { signal, activity: "background" });
}

export function updateCompanySettings(input: CompanySettingsInput,
  settingsVersion: number): Promise<CompanySettings> {
  return apiRequest<CompanySettings>("/api/v1/admin/company", {
    method: "PUT", headers: { "Content-Type": "application/json",
      "If-Match": versionHeader(settingsVersion) }, body: JSON.stringify(input),
  });
}

export function uploadApprovedLogo(file: File, variant: LogoVariant,
  settingsVersion: number): Promise<LogoAsset> {
  const query = new URLSearchParams({ variant, filename: file.name });
  return apiRequest<LogoAsset>(`/api/v1/admin/brand-assets?${query.toString()}`, {
    method: "POST", headers: { "Content-Type": "image/png",
      "If-Match": versionHeader(settingsVersion) }, body: file,
  });
}

export async function getActiveLogo(id: string, signal?: AbortSignal): Promise<Blob> {
  const blob = await apiRequest<Blob>(
    `/api/v1/admin/brand-assets/${encodeURIComponent(id)}`,
    { signal, activity: "background", responseType: "blob" });
  if (blob.type !== "image/png" || blob.size > 2_000_000) {
    throw new Error("استجابة صورة الشعار غير صالحة.");
  }
  return blob;
}
