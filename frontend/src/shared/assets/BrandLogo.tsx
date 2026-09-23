import { brandAssets } from "./brand";

export function BrandLogo({ className = "" }: { className?: string }) {
  return <img className={["brand__logo", className].filter(Boolean).join(" ")}
    src={brandAssets.monogram} alt="شعار رواد" width={1254} height={1254} />;
}
