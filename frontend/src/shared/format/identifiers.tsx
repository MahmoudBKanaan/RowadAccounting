import type { ReactNode } from "react";
import { formatMoney, sarSymbol } from "./money";
import { orderNumberText } from "./orderNumber";
import { formatMobile } from "./phone";

export function LtrValue({ children, className }: { children: ReactNode; className?: string }) {
  return <bdi dir="ltr" className={className}>{children}</bdi>;
}

export function OrderNumber({ value }: { value: string }) {
  return <LtrValue>{orderNumberText(value)}</LtrValue>;
}

export function PhoneNumber({ value }: { value: string | null | undefined }) {
  const formatted = formatMobile(value);
  return formatted ? <LtrValue>{formatted}</LtrValue> : null;
}

export function FilePath({ value }: { value: string }) {
  return <LtrValue>{value}</LtrValue>;
}

export function SarAmount({ value }: { value: string }) {
  return <span className="formatted-amount"><LtrValue>{formatMoney(value)}</LtrValue>
    {" "}{sarSymbol}</span>;
}
