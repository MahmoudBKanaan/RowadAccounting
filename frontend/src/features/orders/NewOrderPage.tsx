import { useState } from "react";
import { useSession } from "../../app/SessionProvider";
import { hasGrant } from "../../app/session";
import { OrderEditor } from "./OrderEditor";
import { CompletePaymentForm } from "./CompletePaymentForm";
import "./orders.css";

/** One entry point for creating an order or collecting its outstanding balance. */
export function NewOrderPage() {
  const { me } = useSession();
  const canCreate = hasGrant(me, "orders.create");
  const canCollect = hasGrant(me, "payments.confirm")
    && (hasGrant(me, "orders.read.all") || hasGrant(me, "orders.read.own"));
  const [mode, setMode] = useState<"new" | "complete">(canCreate ? "new" : "complete");
  return <div className="new-order-mode">
    <div className="new-order-mode__choices" role="group" aria-label="نوع العملية">
      {canCreate && <button type="button" aria-pressed={mode === "new"}
        onClick={() => setMode("new")}>طلب جديد</button>}
      {canCollect && <button type="button" aria-pressed={mode === "complete"}
        onClick={() => setMode("complete")}>استكمال سداد طلب سابق</button>}
    </div>
    {mode === "complete" && canCollect ? <CompletePaymentForm /> : canCreate ? <OrderEditor /> : null}
  </div>;
}
