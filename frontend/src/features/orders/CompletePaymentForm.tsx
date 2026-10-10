import { useRef, useState, type FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { ApiError } from "../../shared/api/client";
import { type CommandIntent, type CommandState, preparePaymentCommand,
  finishCommand, discardUnsubmittedCommand, unresolvedCommands } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { useSession } from "../../app/SessionProvider";
import { normalizeDecimalInput } from "../../shared/format/money";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import { getOrder, listOrders } from "./ordersApi";

type PaymentResult = { id: string; orderId: string; orderStatus: string;
  totalPaid: string; remainingBalance: string };

function cents(text: string): bigint | null {
  if (!/^(0|[1-9][0-9]*)(?:\.[0-9]{1,2})?$/.test(text)) return null;
  const [whole, fraction = ""] = text.split(".");
  return BigInt(whole) * 100n + BigInt(fraction.padEnd(2, "0") || "0");
}

export function CompletePaymentForm() {
  const { me } = useSession();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const connection = useConnectionState();
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  const [resumed] = useState(() => unresolvedCommands<PaymentResult>("payments.confirm")[0] ?? null);
  const [selectedId, setSelectedId] = useState<string | null>(resumed?.id.slice("payment:".length) ?? null);
  const [amount, setAmount] = useState("");
  const [state, setState] = useState<CommandState<PaymentResult> | null>(resumed?.intent.state ?? null);
  const [busy, setBusy] = useState(false);
  const intent = useRef<CommandIntent<PaymentResult> | null>(resumed?.intent ?? null);
  const orders = useQuery({ queryKey: ["partial-orders", me?.id, search, page],
    queryFn: ({ signal }) => listOrders({ page, size: 20, search,
      status: "PARTIALLY_PAID", sort: "createdAt:desc" }, signal), retry: false });
  const selected = useQuery({ queryKey: ["order-detail", selectedId],
    queryFn: ({ signal }) => getOrder(selectedId!, signal),
    enabled: Boolean(selectedId), retry: false });
  const order = selected.data?.status === "PARTIALLY_PAID" ? selected.data : null;
  const normalized = normalizeDecimalInput(amount.trim());
  const entered = cents(normalized);
  const balance = order ? cents(order.remainingBalance) : null;
  const amountError = amount && (entered === null || entered <= 0n || balance === null
    || entered > balance) ? "أدخل مبلغاً أكبر من صفر ولا يتجاوز الرصيد المتبقي." : "";
  const uncertain = state?.kind === "uncertain";

  async function finish(result: CommandState<PaymentResult>) {
    setState(result);
    if (result.kind === "confirmed") {
      finishCommand(`payment:${result.result.orderId}`); intent.current = null;
      await cache.invalidateQueries({ queryKey: ["orders"] });
      await cache.invalidateQueries({ queryKey: ["payment-tracking"] });
      await cache.invalidateQueries({ queryKey: ["partial-orders"] });
      await cache.invalidateQueries({ queryKey: ["order-detail", result.result.orderId] });
      await cache.invalidateQueries({ queryKey: ["task-eligible-orders"] });
      await cache.invalidateQueries({ queryKey: ["task-order-items", result.result.orderId] });
      navigate(`/orders/${encodeURIComponent(result.result.orderId)}`, { replace: true });
    }
  }

  async function reconcile() {
    if (!intent.current || busy || connection !== "online") return;
    setBusy(true);
    try { await finish(await intent.current.reconcile()); }
    finally { setBusy(false); }
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (uncertain) { await reconcile(); return; }
    if (!order || !entered || entered <= 0n || balance === null || entered > balance
      || busy || connection !== "online") return;
    setBusy(true);
    try {
      const exactAmount = `${entered / 100n}.${String(entered % 100n).padStart(2, "0")}`;
      if (!intent.current || ["rejected", "conflict"].includes(intent.current.state.kind)) {
        const intentId = `payment:${order.id}`;
        if (intent.current) finishCommand(intentId);
        intent.current = preparePaymentCommand<PaymentResult>(order.id, { amount: exactAmount });
      }
      await finish(await intent.current.submit());
    } finally { setBusy(false); }
  }

  function changeAmount(value: string) {
    if (busy || uncertain || intent.current?.state.kind === "sending") return;
    if (intent.current && selectedId) {
      const id = `payment:${selectedId}`;
      if (["ready", "unsubmitted"].includes(intent.current.state.kind)) discardUnsubmittedCommand(id);
      else finishCommand(id);
    }
    intent.current = null; setAmount(value); setState(null);
  }

  return <section className="complete-payment" aria-labelledby="complete-payment-title">
    <p className="eyebrow">سداد طلب سابق</p>
    <h1 id="complete-payment-title">استكمال سداد طلب سابق</h1>
    <p>اختر طلباً مدفوعاً جزئياً. تُضاف الدفعة إلى رقم الطلب نفسه، دون إنشاء بنود جديدة.</p>
    <label htmlFor="partial-order-search">ابحث برقم الطلب أو اسم العميل أو جواله</label>
    <input id="partial-order-search" type="search" value={search} disabled={busy || uncertain}
      onChange={(event) => { setSearch(event.target.value); setPage(0); setSelectedId(null); }} />
    {orders.isPending && <p role="status">جارٍ تحميل الطلبات…</p>}
    {orders.isError && <p role="alert">{orders.error instanceof ApiError
      ? orders.error.message : "تعذر تحميل الطلبات."}</p>}
    {orders.data && <div className="complete-payment__list" role="radiogroup" aria-label="الطلبات المدفوعة جزئياً">
      {orders.data.items.map((item) => <button type="button" role="radio" key={item.id}
        aria-checked={selectedId === item.id} className="complete-payment__order" disabled={uncertain || busy}
        onClick={() => { setSelectedId(item.id); setAmount(""); setState(null); intent.current = null; }}>
        <strong>طلب <OrderNumber value={item.number} /></strong>
        <span>{item.customerName || "عميل غير مذكور"}</span>
        <span>المتبقي <SarAmount value={item.remainingBalance} /></span>
      </button>)}
      {orders.data.items.length === 0 && <p>لا توجد طلبات مدفوعة جزئياً لهذه النتائج.</p>}
    </div>}
    {orders.data && orders.data.totalElements > 20 && <div className="complete-payment__pages">
      <button type="button" disabled={page === 0} onClick={() => setPage(page - 1)}>السابق</button>
      <span>صفحة {page + 1}</span>
      <button type="button" disabled={(page + 1) * 20 >= orders.data.totalElements}
        onClick={() => setPage(page + 1)}>التالي</button>
    </div>}
    {selected.isPending && selectedId && <p role="status">جارٍ تحميل رصيد الطلب…</p>}
    {selectedId && selected.isError && <p role="alert">تعذر تحميل الطلب المحدد.</p>}
    {selected.data && !order && <p role="alert">لم يعد لهذا الطلب سداد جزئي. حدّث القائمة.</p>}
    {uncertain && <div role="alert">
      <p>قد تكون الدفعة سُجلت رغم فقد الرد. تحقق بالمفتاح نفسه قبل أي محاولة أخرى.</p>
      <button type="button" disabled={busy || connection !== "online"}
        onClick={() => { void reconcile(); }}>التحقق من نتيجة الدفعة</button>
    </div>}
    {order && <form onSubmit={(event) => { void submit(event); }} className="complete-payment__form">
      <h2>طلب <OrderNumber value={order.number} /></h2>
      <dl><div><dt>إجمالي الطلب</dt><dd><SarAmount value={order.grossTotal} /></dd></div>
        <div><dt>المدفوع</dt><dd><SarAmount value={order.paidTotal} /></dd></div>
        <div><dt>المتبقي</dt><dd><SarAmount value={order.remainingBalance} /></dd></div></dl>
      <label htmlFor="partial-payment-amount">المبلغ المستلم الآن (ر.س)</label>
      <input id="partial-payment-amount" type="text" inputMode="decimal" dir="ltr"
        value={amount} disabled={busy || uncertain}
        onChange={(event) => changeAmount(event.target.value)} />
      <button type="button" disabled={busy || uncertain}
        onClick={() => changeAmount(order.remainingBalance)}>استخدام الرصيد المتبقي كاملاً</button>
      {amountError && <p role="alert">{amountError}</p>}
      {state && "message" in state && <p role="alert">{state.message}</p>}
      <button type="submit" disabled={uncertain || busy || connection !== "online" || Boolean(amountError)
        || !entered || entered <= 0n}>
        {busy ? "جارٍ تسجيل الدفعة…" : "تسجيل الدفعة"}</button>
    </form>}
  </section>;
}
