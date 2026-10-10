import { useEffect, useMemo, useRef, useState, type ChangeEvent, type FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "../../app/SessionProvider";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { getUploadCapacity, MAX_TASK_FILE_BYTES } from "../tasks/taskFiles";
import { cancelComplaintFile, complaintDetail, complaintFilePath, complaintList,
  complaintTypes, decideComplaint, myComplaints, stageComplaintFile,
  type ComplaintFilters, type ComplaintSummary } from "./complaintsApi";
import { browserComplaintRetryGuard, complaintPendingMessage } from "./complaintRetry";
import "./complaints.css";

type DraftFile = { id: string; name: string; state: "uploading" | "staged" | "error";
  progress: number; uploadId?: string; error?: string };
const initialFilters: ComplaintFilters = { status: "PENDING", typeCode: "", search: "",
  anonymous: "ALL", from: "", to: "" };
const statusLabel: Record<ComplaintSummary["status"], string> = {
  PENDING: "قيد المعالجة", ACCEPTED: "مقبولة", REJECTED: "مرفوضة",
};

export function ComplaintsPage() {
  const { me } = useSession();
  const cache = useQueryClient();
  const manager = Boolean(me?.protectedManager && me.permissions.includes("complaints.read"));
  const types = useQuery({ queryKey: ["complaint-types"], queryFn: complaintTypes });
  const capacity = useQuery({ queryKey: ["upload-capacity"], queryFn: getUploadCapacity });
  const [anonymous, setAnonymous] = useState(false);
  const [typeCode, setTypeCode] = useState("");
  const [title, setTitle] = useState("");
  const [body, setBody] = useState("");
  const [files, setFiles] = useState<DraftFile[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [page, setPage] = useState(0);
  const [myPage, setMyPage] = useState(0);
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [draftFilters, setDraftFilters] = useState<ComplaintFilters>(initialFilters);
  const [filters, setFilters] = useState<ComplaintFilters>(initialFilters);
  const [selected, setSelected] = useState<string | null>(null);
  const [selectedScope, setSelectedScope] = useState<"manager" | "mine">("mine");
  const [reply, setReply] = useState("");
  const [deciding, setDeciding] = useState(false);
  const [decisionError, setDecisionError] = useState("");
  const [decisionNotice, setDecisionNotice] = useState("");
  const retryGuard = useMemo(() => browserComplaintRetryGuard(me?.id ?? ""), [me?.id]);
  const [attempt, setAttempt] = useState(() => retryGuard.read());
  const [matchingReceived, setMatchingReceived] = useState(false);
  const submitting = useRef(false);
  const decisionInFlight = useRef(false);
  const currentSelection = useRef(selected);
  currentSelection.current = selected;
  const formBlocked = busy || attempt.kind !== "clear";
  const active = useRef(new Map<string, AbortController>());
  const uploadQueue = useRef(Promise.resolve());
  useEffect(() => () => { active.current.forEach((controller) => controller.abort()); }, []);
  const list = useQuery({ queryKey: ["complaints", me?.id, page, filters],
    queryFn: () => complaintList(page, filters),
    enabled: manager });
  const mine = useQuery({ queryKey: ["my-complaints", me?.id, myPage],
    queryFn: () => myComplaints(myPage), enabled: Boolean(me) });
  const detail = useQuery({ queryKey: ["complaint", me?.id, selected],
    queryFn: () => complaintDetail(selected!), enabled: selected !== null });
  useEffect(() => {
    const refresh = () => setAttempt(retryGuard.read());
    refresh();
    window.addEventListener("storage", refresh);
    window.addEventListener("pageshow", refresh);
    window.addEventListener("rowad:complaint-attempt", refresh);
    window.addEventListener("focus", refresh);
    return () => { window.removeEventListener("storage", refresh); window.removeEventListener("pageshow", refresh);
      window.removeEventListener("rowad:complaint-attempt", refresh); window.removeEventListener("focus", refresh); };
  }, [retryGuard]);
  useEffect(() => {
    let cancelled = false;
    setMatchingReceived(false);
    if (attempt.kind === "pending" && selectedScope === "mine" && detail.data) {
      void retryGuard.matches(detail.data).then((matches) => {
        if (!cancelled) setMatchingReceived(matches);
      }).catch(() => { /* Remain blocked if the browser cannot compare the digest. */ });
    }
    return () => { cancelled = true; };
  }, [attempt, selectedScope, detail.data, retryGuard]);

  async function upload(file: File, id: string, controller: AbortController) {
    try {
      const staged = await stageComplaintFile(file, controller.signal, (sent, total) =>
        setFiles((current) => current.map((entry) => entry.id === id
          ? { ...entry, progress: Math.floor(sent * 100 / total) } : entry)));
      if (staged.status !== "STAGED") throw new Error("لم يكتمل رفع الملف.");
      setFiles((current) => current.map((entry) => entry.id === id
        ? { ...entry, state: "staged", progress: 100, uploadId: staged.uploadId } : entry));
    } catch (failure) {
      if (!controller.signal.aborted) setFiles((current) => current.map((entry) => entry.id === id
        ? { ...entry, state: "error", error: failure instanceof Error ? failure.message
          : "تعذر رفع الملف." } : entry));
    } finally { active.current.delete(id); void capacity.refetch(); }
  }

  function pick(event: ChangeEvent<HTMLInputElement>) {
    if (formBlocked) return;
    const chosen = Array.from(event.target.files ?? []);
    event.target.value = "";
    if (chosen.length === 0) return;
    if (files.length + chosen.length > 10) {
      setError("الحد الأقصى عشرة ملفات للشكوى."); return;
    }
    if (chosen.some((file) => file.size < 1 || file.size > MAX_TASK_FILE_BYTES)) {
      setError("حجم كل ملف يجب أن يكون بين ١ و٢٠ ميجابايت."); return;
    }
    setError("");
    const pending = chosen.map((file) => ({ id: crypto.randomUUID(), name: file.name,
      state: "uploading" as const, progress: 0 }));
    const controllers = pending.map(() => new AbortController());
    pending.forEach((entry, index) => active.current.set(entry.id, controllers[index]));
    setFiles((current) => [...current, ...pending]);
    // Keep all file-picker batches within the server's stream admission limit.
    chosen.forEach((file, index) => {
      uploadQueue.current = uploadQueue.current.then(async () => {
        if (controllers[index].signal.aborted) {
          active.current.delete(pending[index].id); return;
        }
        await upload(file, pending[index].id, controllers[index]);
      });
    });
  }

  async function remove(file: DraftFile) {
    if (formBlocked) return;
    if (file.state === "uploading") active.current.get(file.id)?.abort();
    if (file.uploadId) {
      try { await cancelComplaintFile(file.uploadId); }
      catch (failure) { setError(failure instanceof Error ? failure.message : "تعذر حذف الملف."); return; }
    }
    setFiles((current) => current.filter((entry) => entry.id !== file.id));
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting.current || !me) return;
    if (retryGuard.read().kind !== "clear") { setAttempt(retryGuard.read()); return; }
    setError(""); setNotice("");
    if (!typeCode || !title.trim() || !body.trim() || title.trim().length > 200
        || body.trim().length > 5000) {
      setError("اختر نوع الشكوى وأدخل عنواناً ونصاً ضمن الحدود المسموحة."); return;
    }
    if (files.some((file) => file.state !== "staged" || !file.uploadId)) {
      setError("انتظر اكتمال رفع كل الملفات أو أزل الملفات المتعثرة."); return;
    }
    submitting.current = true; setBusy(true);
    try {
      await retryGuard.submit({ anonymous, typeCode, title: title.trim(), body: body.trim(),
        uploadIds: files.map((file) => file.uploadId!) }, () => {
          setAttempt(retryGuard.read());
          // A prior mounted page can finish after an SPA navigation in this tab.
          window.dispatchEvent(new Event("rowad:complaint-attempt"));
        });
      setTitle(""); setBody(""); setTypeCode(""); setAnonymous(false); setFiles([]);
      setNotice("أُرسلت الشكوى إلى مدير النظام.");
      setMyPage(0);
      void cache.invalidateQueries({ queryKey: ["my-complaints", me?.id] });
      if (manager) void cache.invalidateQueries({ queryKey: ["complaints"] });
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : "تعذر إرسال الشكوى. تحقّق من الاتصال.");
    } finally { submitting.current = false; setBusy(false); }
  }

  async function confirmReceived() {
    if (!selected || selectedScope !== "mine" || attempt.kind !== "pending" || busy) return;
    setBusy(true); setError("");
    try {
      // Reauthorize and compare fresh server data, not a cached/copied detail.
      const received = await complaintDetail(selected);
      await retryGuard.acknowledgeReceived(received, attempt.marker.id);
      setTitle(""); setBody(""); setTypeCode(""); setAnonymous(false); setFiles([]);
      setAttempt(retryGuard.read());
      setNotice("تم تأكيد استلام الشكوى المعروضة. لم يُرسل طلب آخر.");
    } catch { setError(complaintPendingMessage); setAttempt(retryGuard.read()); }
    finally { setBusy(false); }
  }

  function choose(id: string, scope: "manager" | "mine") {
    setSelected(id); setSelectedScope(scope); setReply("");
    setDecisionError(""); setDecisionNotice("");
  }

  async function decide(status: "ACCEPTED" | "REJECTED") {
    if (!manager || selectedScope !== "manager" || !selected || !detail.data
        || detail.data.complaint.status !== "PENDING" || decisionInFlight.current) return;
    setDecisionError(""); setDecisionNotice("");
    if (!reply.trim() || reply.trim().length > 2000) {
      setDecisionError("اكتب رداً للمنشئ لا يتجاوز ٢٠٠٠ حرف."); return;
    }
    const complaintId = selected;
    decisionInFlight.current = true; setDeciding(true);
    try {
      const updated = await decideComplaint(complaintId, { status, reply: reply.trim(),
        version: detail.data.complaint.version });
      cache.setQueryData(["complaint", me?.id, complaintId], updated);
      await Promise.all([cache.invalidateQueries({ queryKey: ["complaints"] }),
        cache.invalidateQueries({ queryKey: ["my-complaints", me?.id] })]);
      if (currentSelection.current === complaintId) {
        setReply("");
        setDecisionNotice(status === "ACCEPTED" ? "قُبلت الشكوى وأُرسل الرد للمنشئ."
          : "رُفضت الشكوى وأُرسل الرد للمنشئ.");
      }
    } catch (failure) {
      if (currentSelection.current === complaintId) setDecisionError(
        "لم تتضح نتيجة حفظ القرار. جارٍ تحديث التفاصيل؛ راجع الحالة والرد قبل أي محاولة أخرى.");
      try {
        const current = await complaintDetail(complaintId);
        cache.setQueryData(["complaint", me?.id, complaintId], current);
        if (currentSelection.current === complaintId && current.complaint.status !== "PENDING") {
          setDecisionError(""); setReply("");
          setDecisionNotice("تمت معالجة الشكوى. تظهر الحالة والرد المحفوظان أدناه؛ لم يُرسل قرار آخر.");
        } else if (currentSelection.current === complaintId) setDecisionError(
          failure instanceof Error ? `${failure.message} الحالة الحالية قيد المعالجة؛ يمكن إعادة القرار بعد مراجعتها.`
            : "الحالة الحالية قيد المعالجة؛ راجع التفاصيل قبل إعادة القرار.");
      } catch { /* Keep the explicit uncertain-result message; never replay automatically. */ }
      void cache.invalidateQueries({ queryKey: ["complaints"] });
      void cache.invalidateQueries({ queryKey: ["my-complaints", me?.id] });
    } finally { decisionInFlight.current = false; setDeciding(false); }
  }

  const typeLabel = (code: string) => types.data?.find((type) => type.code === code)?.labelAr ?? code;
  return <section className="complaints" aria-labelledby="complaints-title">
    <header className="complaints__card complaints__hero"><p className="eyebrow">صوتك يصل للإدارة</p>
      <h1 id="complaints-title">الشكاوى</h1>
      <p>أرسل شكواك وتابع قرار المدير وردّه هنا. يمكنك إخفاء اسمك عن المدير عند الإرسال.</p>
    </header>
    <form className="complaints__card complaints__form" onSubmit={(event) => { void submit(event); }}>
      <h2>شكوى جديدة</h2>
      <label className="complaints__choice"><input type="checkbox" checked={anonymous}
        onChange={(event) => setAnonymous(event.target.checked)} disabled={formBlocked} />
        إرسال دون إظهار اسمي للمدير</label>
      {anonymous && <p>لن يظهر اسم حسابك للمدير. تجنب ذكر بياناتك الشخصية في النص أو أسماء الملفات ومحتوياتها.</p>}
      <label>نوع الشكوى<select required value={typeCode} disabled={formBlocked || types.isPending}
        onChange={(event) => setTypeCode(event.target.value)}>
        <option value="">اختر النوع</option>{types.data?.map((type) =>
          <option key={type.code} value={type.code}>{type.labelAr}</option>)}</select></label>
      {types.isError && <p role="alert">تعذر تحميل أنواع الشكاوى. حدّث الصفحة وحاول مرة أخرى.</p>}
      <label>العنوان<input required maxLength={200} value={title} disabled={formBlocked}
        onChange={(event) => setTitle(event.target.value)} /></label>
      <label>نص الشكوى<textarea required maxLength={5000} rows={6} value={body} disabled={formBlocked}
        onChange={(event) => setBody(event.target.value)} /></label>
      <div className="complaints__uploads"><h3>ملفات مرفقة (اختيارية)</h3>
        <p>حتى عشرة ملفات، وبحد أقصى ٢٠ ميجابايت لكل ملف.</p>
        {capacity.data?.messageAr && <p role="status">{capacity.data.messageAr}</p>}
        {capacity.isError && <p role="alert">تعذر التحقق من مساحة رفع الملفات.</p>}
        <label>إضافة ملفات<input type="file" multiple onChange={pick}
          disabled={formBlocked || files.length >= 10 || capacity.data?.level === "BLOCKED"
            || capacity.isError} /></label>
        {files.length > 0 && <ul>{files.map((file) => <li key={file.id}>
          <span>{file.name} — {file.state === "uploading" ? `جارٍ الرفع ${file.progress}%`
            : file.state === "staged" ? "جاهز" : file.error}</span>
          <button type="button" disabled={formBlocked} onClick={() => { void remove(file); }}>إزالة</button>
        </li>)}</ul>}
      </div>
      {error && <p role="alert" className="complaints__error">{error}</p>}
      {attempt.kind === "pending" && !busy && <p role="alert">{complaintPendingMessage}</p>}
      {attempt.kind === "unavailable" && <p role="alert">تعذر تشغيل حماية التكرار. لم يُرسل طلب جديد؛ لا تمسح تخزين المتصفح لتجاوز شكوى ذات نتيجة غير مؤكدة. اطلب مساعدة مشغّل النظام.</p>}
      {notice && <p role="status" className="complaints__success">{notice}</p>}
      <button type="submit" disabled={formBlocked || types.isPending || types.isError}>
        {busy ? "جارٍ الإرسال…" : "إرسال الشكوى"}</button>
    </form>
    <section className="complaints__card" aria-labelledby="my-complaints-title">
      <div className="complaints__row"><h2 id="my-complaints-title">شكاواي ونتائجها</h2>
        <button type="button" onClick={() => { void mine.refetch(); }}>تحديث</button></div>
      {mine.isPending && <p>جارٍ تحميل شكاواك…</p>}
      {mine.isError && <p role="alert">تعذر تحميل شكاواك.</p>}
      {mine.data && <><p>{mine.data.totalElements} شكوى</p>
        {mine.data.items.length === 0 ? <p>لم ترسل شكوى بعد.</p> :
          <div className="complaints__list">{mine.data.items.map((entry) =>
            <button key={entry.id} type="button"
              className={selected === entry.id && selectedScope === "mine"
                ? "complaints__selected" : ""}
              onClick={() => choose(entry.id, "mine")}>
              <span className="complaints__item-head"><strong>{entry.title}</strong>
                <span className="complaints__status" data-status={entry.status}>
                  {statusLabel[entry.status]}</span></span>
              <span>{typeLabel(entry.typeCode)} · {formatRiyadhDateTime(entry.createdAt)}</span>
              {entry.decisionReply && <span className="complaints__reply-preview">
                رد المدير: {entry.decisionReply}</span>}
            </button>)}</div>}
        <div className="complaints__pagination"><button type="button" disabled={myPage === 0}
          onClick={() => { setMyPage(myPage - 1); setSelected(null); }}>السابق</button>
          <span>الصفحة {myPage + 1} من {Math.max(1, Math.ceil(mine.data.totalElements / 20))}</span>
          <button type="button" disabled={(myPage + 1) * 20 >= mine.data.totalElements}
            onClick={() => { setMyPage(myPage + 1); setSelected(null); }}>التالي</button></div>
      </>}
    </section>
    {manager && <section className="complaints__card" aria-labelledby="complaints-list-title">
      <div className="complaints__list-heading"><div><h2 id="complaints-list-title">الشكاوى الواردة</h2>
        <p>تظهر الشكاوى غير المكتملة أولاً بشكل افتراضي.</p></div>
        <div className="complaints__list-actions">
          <button type="button" onClick={() => { void list.refetch(); }}>تحديث</button>
          <button type="button" aria-expanded={filtersOpen} aria-controls="complaints-filters"
            onClick={() => setFiltersOpen(!filtersOpen)}>
            {filtersOpen ? "إخفاء الفلاتر" : "تصفية الشكاوى"}</button>
        </div></div>
      <form id="complaints-filters" className="complaints__filters" hidden={!filtersOpen}
        onSubmit={(event) => { event.preventDefault();
          if (draftFilters.from && draftFilters.to && draftFilters.from > draftFilters.to) return;
          setFilters({ ...draftFilters }); setPage(0); setSelected(null); }}>
        <label>الحالة<select value={draftFilters.status} onChange={(event) =>
          setDraftFilters({ ...draftFilters, status: event.target.value as ComplaintFilters["status"] })}>
          <option value="PENDING">غير مكتملة</option><option value="ALL">جميع الحالات</option>
          <option value="ACCEPTED">مقبولة</option><option value="REJECTED">مرفوضة</option>
        </select></label>
        <label>نوع الشكوى<select value={draftFilters.typeCode} onChange={(event) =>
          setDraftFilters({ ...draftFilters, typeCode: event.target.value })}>
          <option value="">جميع الأنواع</option>{types.data?.map((type) =>
            <option key={type.code} value={type.code}>{type.labelAr}</option>)}</select></label>
        <label>الظهور<select value={draftFilters.anonymous} onChange={(event) =>
          setDraftFilters({ ...draftFilters, anonymous: event.target.value as ComplaintFilters["anonymous"] })}>
          <option value="ALL">الجميع</option><option value="true">مجهولة الاسم</option>
          <option value="false">ظاهرة الاسم</option></select></label>
        <label>بحث في العنوان والنص<input maxLength={100} value={draftFilters.search}
          onChange={(event) => setDraftFilters({ ...draftFilters, search: event.target.value })}
          placeholder="كلمة أو عبارة" /></label>
        <label>من تاريخ<input type="date" value={draftFilters.from}
          onChange={(event) => setDraftFilters({ ...draftFilters, from: event.target.value })} /></label>
        <label>إلى تاريخ<input type="date" min={draftFilters.from || undefined}
          value={draftFilters.to} onChange={(event) =>
            setDraftFilters({ ...draftFilters, to: event.target.value })} /></label>
        <div className="complaints__filter-actions">
          <button type="submit" disabled={Boolean(draftFilters.from && draftFilters.to
            && draftFilters.from > draftFilters.to)}>تطبيق الفلاتر</button>
          <button type="button" onClick={() => { setDraftFilters(initialFilters);
            setFilters(initialFilters); setPage(0); setSelected(null); }}>إعادة الضبط</button>
        </div>
      </form>
      {list.isPending && <p>جارٍ تحميل الشكاوى…</p>}
      {list.isError && <p role="alert">تعذر تحميل الشكاوى.</p>}
      {list.data && <><p>{list.data.totalElements} شكوى مطابقة</p>
        {list.data.items.length === 0 ? <p>لا توجد شكاوى مطابقة لعوامل التصفية.</p> :
          <div className="complaints__list">{list.data.items.map((entry) =>
            <button key={entry.id} type="button"
              className={selected === entry.id && selectedScope === "manager"
                ? "complaints__selected" : ""}
              onClick={() => choose(entry.id, "manager")}>
              <span className="complaints__item-head"><strong>{entry.title}</strong>
                <span className="complaints__status" data-status={entry.status}>
                  {statusLabel[entry.status]}</span></span>
              <span>{typeLabel(entry.typeCode)} · {formatRiyadhDateTime(entry.createdAt)} ·
                {entry.anonymous ? "مجهول" : entry.creatorName}</span>
            </button>)}</div>}
        <div className="complaints__pagination"><button type="button" disabled={page === 0}
          onClick={() => { setPage(page - 1); setSelected(null); }}>السابق</button>
          <span>الصفحة {page + 1} من {Math.max(1, Math.ceil(list.data.totalElements / 20))}</span>
          <button type="button" disabled={(page + 1) * 20 >= list.data.totalElements}
            onClick={() => { setPage(page + 1); setSelected(null); }}>التالي</button></div>
      </>}
    </section>}
    {selected && <section className="complaints__card complaints__detail" aria-labelledby="complaint-detail-title">
      <h2 id="complaint-detail-title">تفاصيل الشكوى</h2>
      {detail.isPending && <p>جارٍ تحميل التفاصيل…</p>}
      {detail.isError && <p role="alert">تعذر تحميل تفاصيل الشكوى.</p>}
      {detail.data && <><h3>{detail.data.complaint.title}</h3>
        {attempt.kind === "pending" && selectedScope === "mine" && matchingReceived &&
          <div><p>هذه الشكوى تطابق نص الإرسال وعدد ملفاته. راجع المحتوى والمرفقات وتاريخ الإرسال، ثم أكد أنها الشكوى التي وصلت؛ لا تؤكد شكوى قديمة مشابهة.</p>
            <button type="button" disabled={busy} onClick={() => { void confirmReceived(); }}>
              راجعت هذه الشكوى وأؤكد استلامها</button></div>}
        <p>{typeLabel(detail.data.complaint.typeCode)} ·
          {selectedScope === "mine" ? "شكواي" : detail.data.complaint.anonymous
            ? "مجهول" : detail.data.complaint.creatorName} ·
          {formatRiyadhDateTime(detail.data.complaint.createdAt)}</p>
        <span className="complaints__status" data-status={detail.data.complaint.status}>
          {statusLabel[detail.data.complaint.status]}</span>
        <p className="complaints__body">{detail.data.body}</p>
        <h3>المرفقات</h3>{detail.data.attachments.length === 0 ? <p>لا توجد مرفقات.</p>
          : <ul>{detail.data.attachments.map((file) => <li key={file.id}>
            <a href={complaintFilePath(selected, file.id)} download>{file.name}</a>
            <span> ({(file.byteSize / 1_000_000).toFixed(1)} ميجابايت)</span>
          </li>)}</ul>}
        {detail.data.complaint.decisionReply && <div className="complaints__result">
          <h3>رد المدير</h3><p className="complaints__body">
            {detail.data.complaint.decisionReply}</p>
          {detail.data.complaint.decidedAt && <small>
            {formatRiyadhDateTime(detail.data.complaint.decidedAt)}</small>}
        </div>}
        {manager && selectedScope === "manager" && detail.data.complaint.status === "PENDING" &&
          <div className="complaints__decision"><h3>قرار المدير</h3>
            <label>الرد إلى منشئ الشكوى<textarea rows={4} maxLength={2000}
              value={reply} disabled={deciding} onChange={(event) => setReply(event.target.value)}
              placeholder="اكتب نتيجة مراجعة الشكوى وسبب القرار" /></label>
            <div className="complaints__decision-actions">
              <button type="button" disabled={deciding || !reply.trim()}
                onClick={() => { void decide("ACCEPTED"); }}>قبول الشكوى</button>
              <button type="button" disabled={deciding || !reply.trim()}
                onClick={() => { void decide("REJECTED"); }}>رفض الشكوى</button>
            </div>
          </div>}
        {decisionError && <p role="alert" className="complaints__error">{decisionError}</p>}
        {decisionNotice && <p role="status" className="complaints__success">{decisionNotice}</p>}
      </>}
    </section>}
  </section>;
}
