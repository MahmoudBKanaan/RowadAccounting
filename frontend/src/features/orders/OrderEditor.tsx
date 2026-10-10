import { useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { useNavigate, useParams } from "react-router";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { listCatalogItems, type CatalogItem } from "../catalog/catalogApi";
import { ApiError } from "../../shared/api/client";
import { type CommandIntent, uncertainMutationFailure } from "../../shared/api/commands";
import { useConnectionState } from "../../shared/api/connection";
import { validateDecimalText } from "../../shared/format/money";
import { parseOptionalMobile } from "../../shared/format/phone";
import { normalizeDigits } from "../../shared/format/digits";
import { OrderNumber, SarAmount } from "../../shared/format/identifiers";
import { MobileField, SelectField, TextField } from "../../shared/forms/Fields";
import { OrderLinesEditor, type EditableLine } from "./OrderLinesEditor";
import { createOrderIntent, getOrder, updateOrder,
  type OrderDetail, type OrderInput, type SavedOrder } from "./ordersApi";
import { fetchOrderPreview, type OrderPreview, type OrderPreviewInput } from "./previewApi";
import "./orders.css";

type Draft = {
  customerName: string; customerPhone: string; buyerVatNumber: string; buyerAddress: string;
  billingType: "CUSTOMER" | "COMPANY"; buyerIdType: string; buyerIdNumber: string;
  buyerStreet: string; buyerBuildingNumber: string; buyerDistrict: string;
  buyerCity: string; buyerPostalCode: string;
  globalDiscount: 0 | 5 | 10 | null;
  lines: EditableLine[];
};

const newLine = (): EditableLine => ({ key: crypto.randomUUID(), catalogItemId: "", categoryId: "",
  quantity: "1.000", itemCount: "1", lengthCm: "", widthCm: "",
  selectedOptionIds: [], linePricing: "NONE", note: "", manualPrice: "" });
const blank = (): Draft => ({ customerName: "", customerPhone: "", buyerVatNumber: "",
  buyerAddress: "", billingType: "CUSTOMER", buyerIdType: "VAT", buyerIdNumber: "",
  buyerStreet: "", buyerBuildingNumber: "", buyerDistrict: "", buyerCity: "",
  buyerPostalCode: "", globalDiscount: 0, lines: [newLine()] });
const optional = (value: string): string | null => value.trim() || null;
const buyerIdOptions = [
  { value: "VAT", label: "رقم التسجيل في ضريبة القيمة المضافة" },
  { value: "TIN", label: "رقم التعريف الضريبي" },
  { value: "CRN", label: "رقم السجل التجاري" },
  { value: "MOM", label: "ترخيص وزارة البلديات والإسكان" },
  { value: "MLS", label: "ترخيص وزارة الموارد البشرية" },
  { value: "700", label: "الرقم الموحد ٧٠٠" },
  { value: "SAG", label: "ترخيص وزارة الاستثمار" },
  { value: "NAT", label: "الهوية الوطنية" },
  { value: "GCC", label: "هوية خليجية" },
  { value: "IQA", label: "رقم الإقامة" },
  { value: "PAS", label: "رقم جواز السفر" },
  { value: "OTH", label: "تعريف آخر" },
] as const;

function buyerErrors(draft: Draft): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!draft.customerName.trim()) errors.customerName = draft.billingType === "COMPANY"
    ? "اسم الشركة القانوني مطلوب." : "اسم العميل مطلوب.";
  if (!draft.customerPhone.trim()) errors.customerPhone = "رقم جوال العميل مطلوب.";
  else try { parseOptionalMobile(draft.customerPhone); }
  catch (failure) { errors.customerPhone = failure instanceof Error ? failure.message
    : "رقم الجوال غير صالح."; }
  if (draft.billingType !== "COMPANY") return errors;
  if (draft.buyerIdType === "VAT") {
    if (!/^3[0-9]{13}3$/.test(normalizeDigits(draft.buyerVatNumber.trim())))
      errors.buyerVatNumber = "أدخل ١٥ رقماً تبدأ وتنتهي بالرقم ٣.";
  } else if (!/^[A-Za-z0-9]{1,30}$/.test(draft.buyerIdNumber.trim())) {
    errors.buyerIdNumber = "أدخل رقم التعريف بحروف وأرقام إنجليزية فقط.";
  }
  for (const [key, label] of [["buyerStreet", "الشارع"], ["buyerDistrict", "الحي"],
    ["buyerCity", "المدينة"]] as const) {
    if (!draft[key].trim()) errors[key] = `${label} مطلوب.`;
  }
  if (!/^[0-9]{4}$/.test(normalizeDigits(draft.buyerBuildingNumber.trim())))
    errors.buyerBuildingNumber = "رقم المبنى يجب أن يتكون من ٤ أرقام.";
  if (!/^[0-9]{5}$/.test(normalizeDigits(draft.buyerPostalCode.trim())))
    errors.buyerPostalCode = "الرمز البريدي يجب أن يتكون من ٥ أرقام.";
  return errors;
}
const wireDecimal = (value: string, scale: number): string => {
  const [whole, fraction = ""] = value.trim().split(".");
  return `${whole}.${fraction.padEnd(scale, "0")}`;
};

function measuredQuantity(line: EditableLine): string | null {
  if (!/^\d+$/.test(line.itemCount)) return null;
  const count = BigInt(line.itemCount);
  if (count < 1n || count > 100000n) return null;
  const milli = (value: string): bigint | null => {
    if (validateDecimalText(value, 3)) return null;
    const [whole, fraction = ""] = value.trim().split(".");
    return BigInt(whole) * 1000n + BigInt(fraction.padEnd(3, "0"));
  };
  let amount: bigint;
  if (line.unit === "المتر الطولي") {
    const length = milli(line.lengthCm);
    if (!length) return null;
    amount = (count * length + 50n) / 100n;
  } else if (line.unit === "المتر المربع") {
    const length = milli(line.lengthCm);
    const width = milli(line.widthCm);
    if (!length || !width) return null;
    amount = (count * length * width + 5000000n) / 10000000n;
  } else if (line.unit) amount = count * 1000n;
  else return null;
  if (amount < 1n || amount > 100000000n) return null;
  return `${amount / 1000n}.${String(amount % 1000n).padStart(3, "0")}`;
}

function configuredInput(line: EditableLine) {
  const quantity = measuredQuantity(line);
  if (!quantity || line.linePricing === "MANUAL" && validateDecimalText(line.manualPrice, 2))
    return null;
  return { quantity, configuration: {
    itemCount: Number(line.itemCount),
    lengthCm: line.unit === "المتر الطولي" || line.unit === "المتر المربع"
      ? wireDecimal(line.lengthCm, 3) : null,
    widthCm: line.unit === "المتر المربع" ? wireDecimal(line.widthCm, 3) : null,
    selectedOptionIds: line.selectedOptionIds,
    discountPercent: line.linePricing === "DISCOUNT_5" ? 5 as const
      : line.linePricing === "DISCOUNT_10" ? 10 as const : 0 as const,
    manualUnitGross: line.linePricing === "MANUAL" ? wireDecimal(line.manualPrice, 2) : null,
  } };
}

function fromSaved(detail: OrderDetail): Draft {
  return {
    customerName: detail.customerName ?? "", customerPhone: detail.customerPhone ?? "",
    buyerVatNumber: detail.buyerVatNumber ?? "", buyerAddress: detail.buyerAddress ?? "",
    billingType: detail.billingType ?? "CUSTOMER",
    buyerIdType: detail.buyerIdType ?? (detail.buyerVatNumber ? "VAT" : "CRN"),
    buyerIdNumber: detail.buyerIdNumber ?? "", buyerStreet: detail.buyerStreet ?? "",
    buyerBuildingNumber: detail.buyerBuildingNumber ?? "",
    buyerDistrict: detail.buyerDistrict ?? "", buyerCity: detail.buyerCity ?? "",
    buyerPostalCode: detail.buyerPostalCode ?? "",
    globalDiscount: detail.discountPercent === 5 ? 5
      : detail.discountPercent === 10 ? 10
        : detail.discountPercent === 0 ? 0 : null,
    lines: detail.lines.map((line) => ({ key: line.id, savedLineId: line.id,
      catalogItemId: line.catalogItemId, categoryNameAr: line.categoryNameAr,
      nameAr: line.nameAr, unit: line.unit,
      catalogUnitGross: line.catalogUnitGross, quantity: line.quantity,
      itemCount: String(line.itemCount === 1 && !line.lengthCm
        && !line.widthCm && Number.isInteger(Number(line.quantity))
        ? Math.max(1, Number(line.quantity)) : line.itemCount),
      // Saved BigDecimal dimensions arrive as JSON numbers; form validation expects text.
      lengthCm: line.lengthCm == null ? (line.unit === "المتر الطولي"
        || line.unit === "المتر المربع" ? (Number(line.quantity) * 100).toFixed(3) : "")
        : String(line.lengthCm),
      widthCm: line.widthCm == null ? (line.unit === "المتر المربع" ? "100.000" : "")
        : String(line.widthCm),
      selectedOptionIds: line.selectedOptionIds ? line.selectedOptionIds.split(",") : [],
      linePricing: line.manualPriceUsed || detail.pricingMode === "MANUAL" ? "MANUAL"
        : line.lineDiscountPercent === 5 ? "DISCOUNT_5"
          : line.lineDiscountPercent === 10 ? "DISCOUNT_10" : "NONE",
      note: line.note ?? "", manualPrice: line.manualPriceUsed || detail.pricingMode === "MANUAL"
        ? line.appliedUnitGross : "" })),
  };
}

function previewFor(draft: Draft, detail?: OrderDetail): OrderPreviewInput | null {
  if (draft.globalDiscount === null || !draft.lines.length || draft.lines.length > 100) return null;
  const items: OrderPreviewInput["items"] = [];
  for (const line of draft.lines) {
    const configured = configuredInput(line);
    if (!line.catalogItemId || !line.savedLineId && line.catalogVersion == null
        || !configured) return null;
    items.push({ catalogItemId: line.catalogItemId,
      ...(!line.savedLineId ? { catalogVersion: line.catalogVersion } : {}),
      ...(line.savedLineId ? { savedLineId: line.savedLineId } : {}),
      ...configured });
  }
  return { ...(detail ? { orderId: detail.id, orderVersion: detail.version } : {}),
    pricingMode: "CATALOG", discountPercent: draft.globalDiscount, items };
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
  // Keep editable fields, preview and If-Match on the same acknowledged snapshot.
  const [loadedDetail, setLoadedDetail] = useState<OrderDetail | null>(null);
  const catalog = useQuery({ queryKey: ["order-editor-catalog"],
    queryFn: async ({ signal }) => {
      const first = await listCatalogItems(0, 100, "", "active", signal);
      const items: CatalogItem[] = [...first.items];
      for (let page = 1; items.length < first.totalElements; page++) {
        const next = await listCatalogItems(page, 100, "", "active", signal);
        if (next.items.length === 0) break;
        items.push(...next.items);
      }
      return items;
    }, retry: false });
  const [preview, setPreview] = useState<{ key: string; value: OrderPreview } | null>(null);
  const [previewError, setPreviewError] = useState<{ key: string; message: string } | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [uncertainEdit, setUncertainEdit] = useState(false);
  const command = useRef<CommandIntent<SavedOrder> | null>(null);

  useEffect(() => {
    if (id && saved.data && loadedId !== id) {
      setDraft(fromSaved(saved.data)); setLoadedDetail(saved.data); setLoadedId(id);
    }
  }, [id, saved.data, loadedId]);
  const detail = editing && loadedId === id ? loadedDetail ?? undefined : undefined;
  const latest = editing ? saved.data : undefined;
  const stale = Boolean(detail && latest && String(detail.version) !== String(latest.version));
  const editable = !editing || latest?.availableActions.some((action) =>
    action.name === "UPDATE" && action.permitted) === true;
  const selectedCatalog = useMemo(() => (catalog.data ?? []).filter((item) => item.active
    && item.grossPrice !== null), [catalog.data]);
  const previewDraft = useMemo(() => previewFor(draft, detail), [draft, detail]);
  const previewKey = previewDraft ? JSON.stringify(previewDraft) : null;
  const confirmed = previewKey && preview?.key === previewKey ? preview.value : null;
  const currentPreviewError = previewKey && previewError?.key === previewKey
    ? previewError.message : "";
  const uncertainCreate = command.current?.state.kind === "uncertain";
  const formLocked = busy || uncertainCreate || uncertainEdit || stale || !editable;
  const saveBlocked = formLocked || connection !== "online" || editing && saved.isError;

  useEffect(() => {
    if (!previewDraft || !previewKey || !editable || stale || connection !== "online" || editing && loadedId !== id) return;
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
  }, [previewKey, editable, stale, connection, editing, loadedId, id]);

  function change(update: (old: Draft) => Draft) {
    if (uncertainCreate || uncertainEdit) return;
    command.current = null; setDraft(update); setError(""); setFieldErrors({});
  }

  function input(): OrderInput {
    if (draft.globalDiscount === null) throw new Error("اختر خصماً عاماً مسموحاً قبل حفظ الطلب.");
    const customerName = optional(draft.customerName);
    const phone = parseOptionalMobile(draft.customerPhone);
    if (!customerName) throw new Error(draft.billingType === "COMPANY"
      ? "اسم الشركة القانوني مطلوب." : "اسم العميل مطلوب.");
    if (!phone) throw new Error("رقم جوال العميل مطلوب.");
    const company = draft.billingType === "COMPANY";
    return { customerName, customerPhone: phone,
      billingType: draft.billingType,
      buyerVatNumber: company && draft.buyerIdType === "VAT"
        ? normalizeDigits(draft.buyerVatNumber.trim()) : null,
      buyerAddress: null,
      buyerIdType: company ? draft.buyerIdType : null,
      buyerIdNumber: company && draft.buyerIdType !== "VAT"
        ? optional(draft.buyerIdNumber) : null,
      buyerStreet: company ? optional(draft.buyerStreet) : null,
      buyerBuildingNumber: company ? normalizeDigits(draft.buyerBuildingNumber.trim()) : null,
      buyerDistrict: company ? optional(draft.buyerDistrict) : null,
      buyerCity: company ? optional(draft.buyerCity) : null,
      buyerPostalCode: company ? normalizeDigits(draft.buyerPostalCode.trim()) : null,
      buyerCountryCode: company ? "SA" : null,
      pricingMode: "CATALOG", discountPercent: draft.globalDiscount,
      items: draft.lines.map((line) => {
        const configured = configuredInput(line);
        if (!configured) throw new Error("أكمل قياسات وتسعير كل بند.");
        return { catalogItemId: line.catalogItemId,
        ...(!line.savedLineId ? { catalogVersion: line.catalogVersion } : {}),
        ...(line.savedLineId ? { savedLineId: line.savedLineId } : {}),
        ...configured, note: optional(line.note),
        ...(editing ? { refreshCatalog: false } : {}) }; }) };
  }

  async function goToSaved(result: SavedOrder) {
    await cache.invalidateQueries({ queryKey: ["orders"] });
    await cache.invalidateQueries({ queryKey: ["order-detail", result.id] });
    if (!editing) await cache.invalidateQueries({ queryKey: ["order-editor-catalog"] });
    navigate(`/orders/${encodeURIComponent(result.id)}`, { replace: true });
  }

  async function save(event: FormEvent) {
    event.preventDefault();
    if (saveBlocked) return;
    const customerErrors = buyerErrors(draft);
    if (Object.keys(customerErrors).length) {
      setFieldErrors(customerErrors);
      setError("أكمل بيانات المشتري المطلوبة قبل حفظ الطلب.");
      return;
    }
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
      if (detail && uncertainMutationFailure(failure)) {
        setUncertainEdit(true);
        setError("أُرسل التعديل لكن نتيجته غير مؤكدة. لا تُعد الحفظ؛ افحص الطلب المحفوظ أولاً.");
      } else if (failure instanceof ApiError) {
        setFieldErrors(failure.detail.fieldErrors ?? {});
        setError(failure.status === 409 ? `${failure.message} راجع البيانات أو حمّل النسخة الأحدث.`
          : failure.message);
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
  if (editing && saved.isError && !detail) return <section className="order-editor" role="alert">
    <h1>تعذر تحميل الطلب للتعديل</h1>
    <p>{saved.error instanceof ApiError ? saved.error.message : "تعذر تحميل الطلب من الخادم المحلي."}</p>
    <button type="button" onClick={() => { void saved.refetch(); }}>إعادة المحاولة</button>
  </section>;


  return <section className="order-editor" aria-labelledby="order-editor-title">
    <p className="eyebrow">{editing ? "تعديل مسودة الطلب" : "طلب جديد"}</p>
    <h1 id="order-editor-title">{editing ? <>تعديل الطلب رقم <OrderNumber value={detail!.number} /></>
      : "إنشاء طلب"}</h1>
    <p>الأسعار والإجماليات من الخادم. لا يُنشأ رقم طلب حتى ينجح الحفظ.</p>
    {catalog.isError && <p role="alert">تعذر تحميل الكتالوج النشط. أعد المحاولة قبل إضافة بند جديد.</p>}
    {editing && detail && saved.isError && <p role="alert">
      تعذر تحديث السجل. النص غير المحفوظ باقٍ؛ افحص الاتصال ثم أعد قراءة السجل قبل الحفظ.
      <button type="button" onClick={() => { void saved.refetch(); }}>إعادة قراءة السجل (مع الاحتفاظ بالنص)</button>
    </p>}
    {stale && <p className="order-editor__error" role="alert">
      تغير الطلب في جلسة أخرى. النص غير المحفوظ باقٍ؛ حمّل النسخة الأحدث قبل الحفظ.
    </p>}
    {editing && detail && !editable && <p role="alert">{latest?.availableActions.find((action) =>
      action.name === "UPDATE")?.reason ?? "هذا الطلب غير متاح للتعديل."} النص غير المحفوظ باقٍ للرجوع إليه.</p>}
    <form noValidate onSubmit={(event) => { void save(event); }}>
      <fieldset disabled={formLocked} className="order-editor__customer"
        aria-labelledby="order-editor-customer-title">
        <h2 id="order-editor-customer-title" className="order-editor__section-title">
          بيانات العميل والمشتري</h2>
        <p className="order-editor__billing-help">{draft.billingType === "COMPANY"
          ? "أدخل اسم الشركة القانوني ورقم جوال التواصل والرقم الضريبي أو تعريفاً آخر والعنوان الوطني السعودي. الفاتورة الرسمية تصدر من النظام المعتمد."
          : "اسم العميل ورقم جواله مطلوبان. المستند الصادر هنا نسخة داخلية، والفاتورة الرسمية تصدر من النظام المعتمد."}</p>
        <SelectField label="نوع الفاتورة" value={draft.billingType}
          options={[{ value: "CUSTOMER", label: "نوع الفاتورة: عميل" },
            { value: "COMPANY", label: "نوع الفاتورة: شركة" }]}
          placeholder={null}
          onChange={(value) => change((old) => ({ ...old,
            billingType: value as Draft["billingType"] }))} />
        <TextField label={draft.billingType === "COMPANY" ? "اسم الشركة القانوني" : "اسم العميل"}
          placeholder={draft.billingType === "COMPANY" ? "اسم الشركة القانوني" : "اسم العميل"}
          maxLength={200} value={draft.customerName}
          error={fieldErrors.customerName}
          onChange={(value) => change((old) => ({ ...old, customerName: value }))} />
        <MobileField label={draft.billingType === "COMPANY" ? "جوال التواصل" : "جوال العميل"}
          placeholder={draft.billingType === "COMPANY" ? "جوال التواصل" : "جوال العميل"}
          optional={false}
          value={draft.customerPhone}
          error={fieldErrors.customerPhone}
          onChange={(value) => change((old) => ({ ...old, customerPhone: value }))} />
        {draft.billingType === "COMPANY" && <>
          <SelectField label="تعريف الشركة" value={draft.buyerIdType}
            placeholder="تعريف الشركة" options={buyerIdOptions}
            onChange={(value) => change((old) => ({ ...old,
              buyerIdType: value }))} />
          {draft.buyerIdType === "VAT" ? <TextField
            label="الرقم الضريبي للشركة" placeholder="الرقم الضريبي للشركة"
            maxLength={15} direction="ltr"
            value={draft.buyerVatNumber} error={fieldErrors.buyerVatNumber}
            onChange={(value) => change((old) => ({ ...old,
              buyerVatNumber: normalizeDigits(value) }))} />
            : <TextField label="رقم تعريف الشركة" placeholder="رقم تعريف الشركة"
              maxLength={30} direction="ltr"
              value={draft.buyerIdNumber} error={fieldErrors.buyerIdNumber}
              onChange={(value) => change((old) => ({ ...old, buyerIdNumber: value }))} />}
          <h3 className="order-editor__billing-subtitle">العنوان الوطني للشركة في السعودية</h3>
          <TextField label="اسم الشارع" placeholder="اسم الشارع"
            maxLength={200} value={draft.buyerStreet}
            error={fieldErrors.buyerStreet} onChange={(value) => change((old) => ({ ...old,
              buyerStreet: value }))} />
          <TextField label="رقم المبنى" placeholder="رقم المبنى"
            maxLength={4} direction="ltr"
            value={draft.buyerBuildingNumber} error={fieldErrors.buyerBuildingNumber}
            onChange={(value) => change((old) => ({ ...old,
              buyerBuildingNumber: normalizeDigits(value) }))} />
          <TextField label="الحي" placeholder="الحي"
            maxLength={100} value={draft.buyerDistrict}
            error={fieldErrors.buyerDistrict} onChange={(value) => change((old) => ({ ...old,
              buyerDistrict: value }))} />
          <TextField label="المدينة" placeholder="المدينة"
            maxLength={100} value={draft.buyerCity}
            error={fieldErrors.buyerCity} onChange={(value) => change((old) => ({ ...old,
              buyerCity: value }))} />
          <TextField label="الرمز البريدي" placeholder="الرمز البريدي"
            maxLength={5} direction="ltr"
            value={draft.buyerPostalCode} error={fieldErrors.buyerPostalCode}
            onChange={(value) => change((old) => ({ ...old,
              buyerPostalCode: normalizeDigits(value) }))} />
          <p className="order-editor__billing-country">الدولة: المملكة العربية السعودية (SA)</p>
        </>}
      </fieldset>
      <OrderLinesEditor lines={draft.lines} catalog={selectedCatalog}
        disabled={formLocked} fieldErrors={fieldErrors}
        onChange={(key, patch) => change((old) => ({ ...old,
          lines: old.lines.map((line) => line.key === key ? { ...line, ...patch } : line) }))}
        onAdd={() => change((old) => ({ ...old, lines: [...old.lines, newLine()] }))}
        onRemove={(key) => change((old) => ({ ...old,
          lines: old.lines.filter((line) => line.key !== key) }))} />
      <fieldset className="order-editor__pricing" aria-labelledby="order-editor-discount-title"
        disabled={formLocked}>
        <h2 id="order-editor-discount-title" className="order-editor__section-title">خصم الطلب العام</h2>
        <SelectField label="خصم لجميع البنود"
          value={draft.globalDiscount === null ? "" : String(draft.globalDiscount)}
          options={[{ value: "0", label: "بدون خصم عام" },
            { value: "5", label: "٥٪" }, { value: "10", label: "١٠٪" }]}
          onChange={(value) => change((old) => ({ ...old,
            globalDiscount: value ? Number(value) as 0 | 5 | 10 : null }))} />
        {detail?.discountPercent === 20 && <p role="status">
          كان هذا الطلب محفوظاً بخصم عام ٢٠٪. اختر ٠٪ أو ٥٪ أو ١٠٪ وراجع الإجمالي قبل الحفظ.
        </p>}
        <p>يُطبّق على كل بند الخصم الأكبر بين خصم البند والخصم العام، مرة واحدة.</p>
      </fieldset>
      <section className="price-summary" aria-labelledby="order-editor-summary">
        <h2 id="order-editor-summary">ملخص السعر المعتمد من الخادم</h2>
        {!previewDraft && <p role="status">أكمل البنود والكميات والأسعار المطلوبة للمعاينة.</p>}
        {previewDraft && !confirmed && !currentPreviewError &&
          <p role="status">جارٍ حساب المعاينة من الخادم…</p>}
        {currentPreviewError && <p role="alert">{currentPreviewError}</p>}
        {confirmed && <div aria-live="polite"><p>معاينة فقط؛ لم يُحفظ الطلب بعد.</p>
          {confirmed.manualReviewRequired && <p role="status" className="order-editor__review">
            يحتوي الطلب على سعر يدوي وسيظهر بعلامة مراجعة المدير. يمكن متابعة الدفع والفاتورة والإنتاج.</p>}
          <ul>{confirmed.lines.map((line) => <li key={line.position}>
            {line.nameAr}: {line.quantity} {line.unit} × <SarAmount value={line.appliedUnitGross} />
            {line.selectedOptionLabels && ` — ${line.selectedOptionLabels}`}
            {Math.max(line.lineDiscountPercent, draft.globalDiscount ?? 0) > 0
              && ` — خصم ${Math.max(line.lineDiscountPercent, draft.globalDiscount ?? 0)}٪`}
            {line.manualPriceUsed && " — سعر يدوي"}
            {" = "}<SarAmount value={line.grossAfterDiscount} />
          </li>)}</ul><dl>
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
      {editing && (error || stale || !editable) && !uncertainEdit && <button type="button" disabled={busy || connection !== "online"}
        onClick={() => { void saved.refetch().then((result) => {
          if (result.isSuccess && result.data) { setDraft(fromSaved(result.data)); setLoadedDetail(result.data); setError(""); setFieldErrors({}); }
        }); }}>تحميل أحدث نسخة (سيُستبدل النص غير المحفوظ)</button>}
      <button type="submit" disabled={saveBlocked || !confirmed}>
        {busy ? "جارٍ الحفظ…" : editing ? "حفظ التعديلات" : "إنشاء الطلب"}</button>
    </form>
  </section>;
}
