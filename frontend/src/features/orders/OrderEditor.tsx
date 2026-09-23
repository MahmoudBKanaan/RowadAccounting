import { useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { useNavigate, useParams } from "react-router";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { listCatalogItems, type CatalogItem } from "../catalog/catalogApi";
import { ApiError } from "../../shared/api/client";
import { type CommandIntent, uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { validateDecimalText } from "../../shared/format/money";
import { parseOptionalMobile } from "../../shared/format/phone";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import { MobileField, SelectField, TextAreaField, TextField } from "../../shared/forms/Fields";
import { OrderLinesEditor, type EditableLine } from "./OrderLinesEditor";
import { createOrderIntent, getOrder, updateOrder,
  type OrderDetail, type OrderInput, type SavedOrder } from "./ordersApi";
import { fetchOrderPreview, type OrderPreview, type OrderPreviewInput } from "./previewApi";
import "./orders.css";

type Mode = "CATALOG" | "MANUAL";
type Discount = 0 | 5 | 10 | 20;
type Draft = {
  customerName: string; customerPhone: string; buyerVatNumber: string; buyerAddress: string;
  mode: Mode; discount: Discount; lines: EditableLine[];
};

const newLine = (): EditableLine => ({ key: crypto.randomUUID(), catalogItemId: "",
  quantity: "1.000", note: "", manualPrice: "" });
const blank = (): Draft => ({ customerName: "", customerPhone: "", buyerVatNumber: "",
  buyerAddress: "", mode: "CATALOG", discount: 0, lines: [newLine()] });
const optional = (value: string): string | null => value.trim() || null;
const wireDecimal = (value: string, scale: number): string => {
  const [whole, fraction = ""] = value.trim().split(".");
  return `${whole}.${fraction.padEnd(scale, "0")}`;
};

function fromSaved(detail: OrderDetail): Draft {
  return {
    customerName: detail.customerName ?? "", customerPhone: detail.customerPhone ?? "",
    buyerVatNumber: detail.buyerVatNumber ?? "", buyerAddress: detail.buyerAddress ?? "",
    mode: detail.pricingMode, discount: detail.discountPercent as Discount,
    lines: detail.lines.map((line) => ({ key: line.id, savedLineId: line.id,
      catalogItemId: line.catalogItemId, nameAr: line.nameAr, unit: line.unit,
      catalogUnitGross: line.catalogUnitGross, quantity: line.quantity,
      note: line.note ?? "", manualPrice: detail.pricingMode === "MANUAL"
        ? line.appliedUnitGross : "" })),
  };
}

function previewFor(draft: Draft, detail?: OrderDetail): OrderPreviewInput | null {
  if (!draft.lines.length || draft.lines.length > 100) return null;
  const items: OrderPreviewInput["items"] = [];
  for (const line of draft.lines) {
    if (!line.catalogItemId || !line.savedLineId && line.catalogVersion == null
        || validateDecimalText(line.quantity, 3)
        || draft.mode === "MANUAL" && validateDecimalText(line.manualPrice, 2)) return null;
    items.push({ catalogItemId: line.catalogItemId,
      ...(!line.savedLineId ? { catalogVersion: line.catalogVersion } : {}),
      ...(line.savedLineId ? { savedLineId: line.savedLineId } : {}),
      quantity: wireDecimal(line.quantity, 3),
      ...(draft.mode === "MANUAL" ? { unitPriceGross: wireDecimal(line.manualPrice, 2) } : {}) });
  }
  return { ...(detail ? { orderId: detail.id, orderVersion: detail.version } : {}),
    pricingMode: draft.mode, discountPercent: draft.mode === "MANUAL" ? 0 : draft.discount, items };
}

export function OrderEditor() {
  const { id } = useParams();
  const editing = Boolean(id);
  const navigate = useNavigate();
  const cache = useQueryClient();
  const connection = useConnectionState();
  const saved = useQuery({ queryKey: ["order-detail", id],
    queryFn: ({ signal }) => getOrder(id!, signal), enabled: editing, retry: false });
  const [draft, setDraft] = useState<Draft>(blank);
  const [loadedId, setLoadedId] = useState<string | null>(null);
  const [catalogSearch, setCatalogSearch] = useState("");
  const [catalogSeen, setCatalogSeen] = useState<CatalogItem[]>([]);
  const catalog = useQuery({ queryKey: ["order-editor-catalog", catalogSearch],
    queryFn: ({ signal }) => listCatalogItems(0, 100, catalogSearch, "active", signal), retry: false });
  const [preview, setPreview] = useState<{ key: string; value: OrderPreview } | null>(null);
  const [previewError, setPreviewError] = useState<{ key: string; message: string } | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [uncertainEdit, setUncertainEdit] = useState(false);
  const command = useRef<CommandIntent<SavedOrder> | null>(null);

  useEffect(() => {
    if (id && saved.data && loadedId !== id) {
      setDraft(fromSaved(saved.data)); setLoadedId(id);
    }
  }, [id, saved.data, loadedId]);
  useEffect(() => {
    if (catalog.data) setCatalogSeen((old) => {
      const merged = new Map(old.map((item) => [item.id, item]));
      catalog.data.items.forEach((item) => merged.set(item.id, item));
      return [...merged.values()];
    });
  }, [catalog.data]);

  const detail = editing ? saved.data : undefined;
  const editable = !editing || detail?.availableActions.some((action) =>
    action.name === "UPDATE" && action.permitted) === true;
  const selectedCatalog = useMemo(() => catalogSeen.filter((item) => item.active
    && item.grossPrice !== null), [catalogSeen]);
  const previewDraft = useMemo(() => previewFor(draft, detail), [draft, detail]);
  const previewKey = previewDraft ? JSON.stringify(previewDraft) : null;
  const confirmed = previewKey && preview?.key === previewKey ? preview.value : null;
  const currentPreviewError = previewKey && previewError?.key === previewKey
    ? previewError.message : "";
  const uncertainCreate = command.current?.state.kind === "uncertain";
  const formLocked = busy || uncertainCreate || uncertainEdit;
  const saveBlocked = formLocked || connection !== "online";

  useEffect(() => {
    if (!previewDraft || !previewKey || !editable || editing && loadedId !== id) return;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      void fetchOrderPreview(previewDraft, controller.signal).then((value) => {
        setPreview({ key: previewKey, value }); setPreviewError(null);
      }).catch((failure: unknown) => {
        if (controller.signal.aborted) return;
        setPreviewError({ key: previewKey, message: failure instanceof ApiError
          ? failure.message : "تعذر الاتصال بالخادم المحلي لمعاينة السعر." });
      });
    }, 300);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [previewKey, editable, editing, loadedId, id]);

  function change(update: (old: Draft) => Draft) {
    if (uncertainCreate || uncertainEdit) return;
    command.current = null; setDraft(update); setError(""); setFieldErrors({});
  }

  function input(): OrderInput {
    const phone = parseOptionalMobile(draft.customerPhone);
    return { customerName: optional(draft.customerName), customerPhone: phone,
      buyerVatNumber: optional(draft.buyerVatNumber), buyerAddress: optional(draft.buyerAddress),
      pricingMode: draft.mode, discountPercent: draft.mode === "MANUAL" ? 0 : draft.discount,
      items: draft.lines.map((line) => ({ catalogItemId: line.catalogItemId,
        ...(!line.savedLineId ? { catalogVersion: line.catalogVersion } : {}),
        ...(line.savedLineId ? { savedLineId: line.savedLineId } : {}),
        quantity: wireDecimal(line.quantity, 3), note: optional(line.note),
        ...(draft.mode === "MANUAL" ? { unitPriceGross: wireDecimal(line.manualPrice, 2) } : {}),
        ...(editing ? { refreshCatalog: false } : {}) })) };
  }

  async function goToSaved(result: SavedOrder) {
    await cache.invalidateQueries({ queryKey: ["orders"] });
    await cache.invalidateQueries({ queryKey: ["order-detail", result.id] });
    navigate(`/orders/${encodeURIComponent(result.id)}`, { replace: true });
  }

  async function save(event: FormEvent) {
    event.preventDefault();
    if (saveBlocked) return;
    if (!confirmed || !previewKey) {
      setError("انتظر معاينة السعر المعتمدة من الخادم وصحّح أي خطأ قبل الحفظ."); return;
    }
    setBusy(true); setError(""); setFieldErrors({});
    try {
      const body = input();
      if (detail) {
        await goToSaved(await updateOrder(detail.id, detail.version, body));
      } else {
        if (!command.current || ["rejected", "conflict"].includes(command.current.state.kind)) {
          command.current = createOrderIntent(body);
        }
        const state = await command.current.submit();
        if (state.kind === "confirmed") await goToSaved(state.result);
        else {
          if (state.kind === "rejected") setFieldErrors(state.fieldErrors ?? {});
          setError("message" in state ? state.message : "تعذر تأكيد نتيجة الطلب. تحقق من حالته.");
        }
      }
    } catch (failure) {
      if (failure instanceof ApiError) {
        setFieldErrors(failure.detail.fieldErrors ?? {});
        setError(failure.status === 409 ? `${failure.message} راجع البيانات أو حمّل النسخة الأحدث.`
          : failure.message);
      } else if (detail && uncertainMutationFailure(failure)) {
        setUncertainEdit(true);
        setError("أُرسل التعديل لكن نتيجته غير مؤكدة. لا تُعد الحفظ؛ افحص الطلب المحفوظ أولاً.");
      } else setError(failure instanceof Error ? failure.message : "تعذر حفظ الطلب.");
    } finally { setBusy(false); }
  }

  async function reconcileCreate() {
    if (!command.current || command.current.state.kind !== "uncertain") return;
    setBusy(true);
    try {
      const state = await command.current.reconcile();
      if (state.kind === "confirmed") await goToSaved(state.result);
      else setError("message" in state ? state.message : "تعذر تأكيد نتيجة الطلب. تحقق من حالته.");
    } finally { setBusy(false); }
  }

  if (editing && (saved.isPending || loadedId !== id && saved.data)) {
    return <section className="order-editor" role="status">جارٍ تحميل الطلب…</section>;
  }
  if (editing && saved.isError) return <section className="order-editor" role="alert">
    <h1>تعذر تحميل الطلب للتعديل</h1>
    <p>{saved.error instanceof ApiError ? saved.error.message : "تعذر تحميل الطلب من الخادم المحلي."}</p>
    <button type="button" onClick={() => { void saved.refetch(); }}>إعادة المحاولة</button>
  </section>;
  if (editing && detail && !editable) return <section className="order-editor">
    <h1>تعديل الطلب</h1><p role="alert">{detail.availableActions.find((action) =>
      action.name === "UPDATE")?.reason ?? "هذا الطلب غير متاح للتعديل."}</p>
  </section>;

  return <section className="order-editor" aria-labelledby="order-editor-title">
    <p className="eyebrow">{editing ? "تعديل مسودة الطلب" : "طلب جديد"}</p>
    <h1 id="order-editor-title">{editing ? <>تعديل الطلب رقم <OrderNumber value={detail!.number} /></>
      : "إنشاء طلب"}</h1>
    <p>الأسعار والإجماليات من الخادم. لا يُنشأ رقم طلب حتى ينجح الحفظ.</p>
    {catalog.isError && <p role="alert">تعذر تحميل الكتالوج النشط. أعد المحاولة قبل إضافة بند جديد.</p>}
    {catalog.data && catalog.data.totalElements > 100 && <p>
      تظهر أول مئة نتيجة. استخدم البحث للعثور على صنف آخر.</p>}
    <form onSubmit={(event) => { void save(event); }}>
      <fieldset disabled={formLocked} className="order-editor__customer">
        <legend>بيانات العميل والمشتري</legend>
        <TextField label="اسم العميل" optional maxLength={200} value={draft.customerName}
          error={fieldErrors.customerName}
          onChange={(value) => change((old) => ({ ...old, customerName: value }))} />
        <MobileField label="جوال العميل" optional value={draft.customerPhone}
          error={fieldErrors.customerPhone}
          onChange={(value) => change((old) => ({ ...old, customerPhone: value }))} />
        <TextField label="الرقم الضريبي للمشتري" optional maxLength={30}
          value={draft.buyerVatNumber} error={fieldErrors.buyerVatNumber}
          onChange={(value) => change((old) => ({ ...old, buyerVatNumber: value }))} />
        <TextAreaField label="عنوان المشتري" optional maxLength={500}
          value={draft.buyerAddress} error={fieldErrors.buyerAddress}
          onChange={(value) => change((old) => ({ ...old, buyerAddress: value }))} />
      </fieldset>
      <div className="order-editor__pricing">
        <SelectField label="طريقة التسعير" value={draft.mode} disabled={formLocked}
          options={[{ value: "CATALOG", label: "سعر الكتالوج" },
            { value: "MANUAL", label: "سعر يدوي" }]}
          onChange={(value) => change((old) => ({ ...old, mode: value as Mode,
            discount: 0, lines: old.lines.map((line) => ({ ...line, manualPrice: "" })) }))} />
        {draft.mode === "CATALOG" && <SelectField label="الخصم" value={String(draft.discount)}
          disabled={formLocked} options={[0, 5, 10, 20].map((value) =>
            ({ value: String(value), label: `${value}٪` }))}
          onChange={(value) => change((old) => ({ ...old, discount: Number(value) as Discount }))} />}
        {draft.mode === "MANUAL" && <p>السعر اليدوي لكل بند؛ لا يُطبّق معه خصم مسبق.</p>}
      </div>
      <OrderLinesEditor lines={draft.lines} catalog={selectedCatalog}
        catalogSearch={catalogSearch} onCatalogSearch={setCatalogSearch}
        mode={draft.mode} disabled={formLocked} fieldErrors={fieldErrors}
        onChange={(key, patch) => change((old) => ({ ...old,
          lines: old.lines.map((line) => line.key === key ? { ...line, ...patch } : line) }))}
        onAdd={() => change((old) => ({ ...old, lines: [...old.lines, newLine()] }))}
        onRemove={(key) => change((old) => ({ ...old,
          lines: old.lines.filter((line) => line.key !== key) }))} />
      <section className="price-summary" aria-labelledby="order-editor-summary">
        <h2 id="order-editor-summary">ملخص السعر المعتمد من الخادم</h2>
        {!previewDraft && <p role="status">أكمل البنود والكميات والأسعار المطلوبة للمعاينة.</p>}
        {previewDraft && !confirmed && !currentPreviewError &&
          <p role="status">جارٍ حساب المعاينة من الخادم…</p>}
        {currentPreviewError && <p role="alert">{currentPreviewError}</p>}
        {confirmed && <div aria-live="polite"><p>معاينة فقط؛ لم يُحفظ الطلب بعد.</p><dl>
          <div><dt>قبل الخصم</dt><dd><SarAmount value={confirmed.totalBeforeDiscount} /></dd></div>
          <div><dt>الخصم</dt><dd><SarAmount value={confirmed.discountAmount} /></dd></div>
          <div><dt>الصافي</dt><dd><SarAmount value={confirmed.netAmount} /></dd></div>
          <div><dt>ضريبة القيمة المضافة</dt><dd><SarAmount value={confirmed.vatAmount} /></dd></div>
          <div><dt>الإجمالي الشامل</dt><dd><SarAmount value={confirmed.grossTotal} /></dd></div>
        </dl></div>}
      </section>
      {error && <p className="order-editor__error" role="alert">{error}</p>}
      {uncertainCreate && <button type="button" disabled={busy || connection !== "online"}
        onClick={() => { void reconcileCreate(); }}>التحقق من نتيجة الإنشاء بالمفتاح نفسه</button>}
      {uncertainEdit && detail && <a href={`/orders/${encodeURIComponent(detail.id)}`}>
        عرض الطلب المحفوظ للتحقق من نتيجة التعديل</a>}
      {editing && error && !uncertainEdit && <button type="button"
        onClick={() => { void saved.refetch().then((result) => {
          if (result.data) { setDraft(fromSaved(result.data)); setError(""); setFieldErrors({}); }
        }); }}>تحميل أحدث نسخة (سيُستبدل النص غير المحفوظ)</button>}
      <button type="submit" disabled={saveBlocked || !confirmed}>
        {busy ? "جارٍ الحفظ…" : editing ? "حفظ التعديلات" : "إنشاء الطلب"}</button>
    </form>
  </section>;
}
