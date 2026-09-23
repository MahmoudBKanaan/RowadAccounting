import { useEffect, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "../../../app/SessionProvider";
import { ApiError } from "../../../shared/api/client";
import { uncertainMutationFailure } from "../../../shared/api/commands";
import { useConnectionState } from "../../../shared/api/connection";
import { formatRiyadhDateTime } from "../../../shared/format/dates";
import { LtrValue } from "../../../shared/format/identifiers";
import { ConfirmationDialog } from "../../../shared/forms/ConfirmationDialog";
import { ManagedDialog } from "../../../shared/forms/ManagedDialog";
import { TextField } from "../../../shared/forms/Fields";
import { StatusBadge } from "../../../shared/components/StatusBadge";
import { ConflictNotice } from "../../../shared/components/ConflictNotice";
import { ConnectionBanner } from "../../../shared/components/ConnectionBanner";
import { SearchFilter } from "../../../shared/filters/SearchFilter";
import { useListUrlFilters } from "../../../shared/filters/useListUrlFilters";
import { PaginatedTable, type TableColumn } from "../../../shared/tables/PaginatedTable";
import { pageCount } from "../../../shared/tables/page";
import {
  createStaff, deleteOrDeactivateStaff, listRoleOptions, listStaff,
  resetStaffPassword, updateStaff, type RoleOption, type StaffUser,
} from "./api";
import "./users.css";

type Editor = { original: StaffUser | null; username: string; displayName: string;
  active: boolean; roleIds: string[] };
type Confirmation = { kind: "reset" | "delete"; user: StaffUser };
type Secret = { username: string; password: string; expiresAt: string };

function message(error: unknown): string {
  return error instanceof Error ? error.message : "تعذر إكمال العملية. حاول مرة أخرى.";
}

function EditorPanel({ editor, roles, busy, writable, error, conflict, onChange, onClose, onSave, onRefresh }:
  { editor: Editor; roles: RoleOption[]; busy: boolean; writable: boolean;
    error: string; conflict: boolean;
    onChange: (next: Editor) => void; onClose: () => void; onSave: () => void;
    onRefresh: () => void }) {
  const [fieldErrors, setFieldErrors] = useState<{ username?: string; displayName?: string }>({});
  function toggleRole(id: string) {
    onChange({ ...editor, roleIds: editor.roleIds.includes(id)
      ? editor.roleIds.filter((item) => item !== id) : [...editor.roleIds, id] });
  }
  return <ManagedDialog titleId="users-editor-title" onEscape={onClose} busy={busy}>
      <div className="users-dialog__heading">
        <h2 id="users-editor-title">{editor.original ? "تعديل المستخدم" : "إضافة مستخدم"}</h2>
        <button type="button" className="users-text-button" onClick={onClose}>إغلاق</button>
      </div>
      <form noValidate onSubmit={(event) => {
        event.preventDefault();
        const nextErrors = {
          username: Array.from(editor.username.trim()).length < 3
            ? "اسم المستخدم يجب ألا يقل عن ٣ أحرف"
            : Array.from(editor.username.trim()).length > 64
              ? "اسم المستخدم يجب ألا يتجاوز ٦٤ حرفاً" : undefined,
          displayName: !editor.displayName.trim() ? "اسم العرض بالعربية مطلوب"
            : Array.from(editor.displayName.trim()).length > 200
              ? "اسم العرض بالعربية يجب ألا يتجاوز ٢٠٠ حرف" : undefined,
        };
        setFieldErrors(nextErrors);
        if (!nextErrors.username && !nextErrors.displayName) onSave();
      }} className="users-form">
        <ConnectionBanner />
        <TextField label="اسم المستخدم" value={editor.username} autoComplete="off"
          direction="ltr" error={fieldErrors.username} onChange={(value) => {
            setFieldErrors((current) => ({ ...current, username: undefined }));
            onChange({ ...editor, username: value });
          }} />
        <TextField label="اسم العرض بالعربية" value={editor.displayName}
          error={fieldErrors.displayName} onChange={(value) => {
            setFieldErrors((current) => ({ ...current, displayName: undefined }));
            onChange({ ...editor, displayName: value });
          }} />
        <fieldset className="users-roles">
          <legend>الأدوار <span>اختر دوراً واحداً على الأقل</span></legend>
          {roles.map((role) => <label key={role.id} className="users-role-option">
            <input type="checkbox" checked={editor.roleIds.includes(role.id)}
              onChange={() => toggleRole(role.id)} />
            <span>{role.nameAr}</span>
            {role.protectedRole && <small>دور محمي</small>}
          </label>)}
        </fieldset>
        {editor.original && <label className="users-inline-check">
          <input type="checkbox" checked={editor.active}
            onChange={(event) => onChange({ ...editor, active: event.target.checked })} />
          الحساب نشط
        </label>}
        {editor.original && !editor.original.active && editor.active &&
          <p className="users-hint">ستُصدر كلمة مرور مؤقتة جديدة عند إعادة التفعيل.</p>}
        {error && (conflict ? <ConflictNotice message={error} onRefresh={onRefresh} />
          : <p className="users-error" role="alert">{error}</p>)}
        <div className="users-dialog__actions">
          <button type="button" className="users-button users-button--quiet" onClick={onClose}>إلغاء</button>
          <button className="users-button" disabled={busy || !writable || conflict || editor.roleIds.length === 0}>
            {busy ? "جارٍ الحفظ…" : editor.original ? "حفظ التعديلات" : "إنشاء الحساب"}
          </button>
        </div>
      </form>
  </ManagedDialog>;
}

export function UsersPage() {
  const queryClient = useQueryClient();
  const { me } = useSession();
  const writable = useConnectionState() === "online";
  const filters = useListUrlFilters();
  const [editor, setEditor] = useState<Editor | null>(null);
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null);
  const [secret, setSecret] = useState<Secret | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [notice, setNotice] = useState("");

  const staff = useQuery({ queryKey: ["admin-users", me?.id, filters.page, filters.size, filters.search],
    queryFn: ({ signal }) => listStaff(filters.page, filters.size, filters.search, signal),
    enabled: Boolean(me), retry: false });
  const roles = useQuery({ queryKey: ["admin-role-options"],
    queryFn: listRoleOptions, enabled: Boolean(me) });

  useEffect(() => {
    if (staff.data && filters.page >= pageCount(staff.data.totalElements, filters.size)) {
      filters.setPage(pageCount(staff.data.totalElements, filters.size) - 1);
    }
  }, [staff.data, filters.page, filters.size, filters.setPage]);

  async function refresh() {
    await queryClient.invalidateQueries({ queryKey: ["admin-users"] });
  }

  async function save() {
    if (!editor) return;
    setBusy(true); setError(""); setConflict(false); setNotice("");
    try {
      const input = { username: editor.username, displayName: editor.displayName,
        roleIds: editor.roleIds };
      const result = editor.original
        ? await updateStaff(editor.original, { ...input, active: editor.active })
        : await createStaff(input);
      setEditor(null);
      if (result.temporaryPassword && result.expiresAt) {
        setSecret({ username: result.user.username, password: result.temporaryPassword,
          expiresAt: result.expiresAt });
      } else setNotice("حُفظت بيانات المستخدم.");
      await refresh();
    } catch (failure) {
      const uncertain = uncertainMutationFailure(failure);
      setError(uncertain
        ? "قد يكون الطلب قد نُفّذ رغم فقد الرد. لا تعِد إرساله؛ افحص القائمة بعد عودة الاتصال."
        : message(failure));
      setConflict(uncertain || (failure instanceof ApiError && failure.status === 409));
    }
    finally { setBusy(false); }
  }

  async function confirm() {
    if (!confirmation) return;
    setBusy(true); setError(""); setConflict(false); setNotice("");
    try {
      if (confirmation.kind === "reset") {
        const issued = await resetStaffPassword(confirmation.user);
        setSecret({ username: confirmation.user.username,
          password: issued.temporaryPassword, expiresAt: issued.expiresAt });
      } else {
        await deleteOrDeactivateStaff(confirmation.user);
        setNotice("حُذف الحساب غير المستخدم، أو عُطّل إذا كان مرتبطاً بسجلات محفوظة.");
      }
      setConfirmation(null); await refresh();
    } catch (failure) {
      const uncertain = uncertainMutationFailure(failure);
      setError(uncertain
        ? "قد تكون العملية قد نُفّذت رغم فقد الرد. لا تعِد إرسالها؛ افحص السجل بعد عودة الاتصال."
        : message(failure));
      setConflict(uncertain || (failure instanceof ApiError && failure.status === 409));
    }
    finally { setBusy(false); }
  }

  const roleById = new Map((roles.data ?? []).map((role) => [role.id, role.nameAr]));
  function refreshAfterConflict() {
    setEditor(null); setConfirmation(null); setError(""); setConflict(false);
    void refresh();
  }
  const columns: TableColumn<StaffUser>[] = [
    { key: "user", heading: "المستخدم", render: (user) => <>
      <strong>{user.displayName}</strong><span>{user.username}</span></> },
    { key: "roles", heading: "الأدوار", render: (user) => <div className="users-chips">
      {user.roleIds.map((id) => <span key={id}>{roleById.get(id) ?? "دور غير متاح"}</span>)}
    </div> },
    { key: "state", heading: "الحالة", render: (user) =>
      <StatusBadge status={user.active ? "active" : "inactive"} /> },
    { key: "updated", heading: "آخر تعديل", render: (user) =>
      <LtrValue className="users-date">{formatRiyadhDateTime(user.updatedAt)}</LtrValue> },
    { key: "actions", heading: "الإجراءات", render: (user) => <div className="users-actions">
        <button type="button" disabled={!writable} onClick={() => { setError(""); setConflict(false); setEditor({ original: user,
        username: user.username, displayName: user.displayName,
        active: user.active, roleIds: [...user.roleIds] }); }}>تعديل</button>
      {user.active && <button type="button" disabled={!writable} onClick={() => { setError(""); setConflict(false);
        setConfirmation({ kind: "reset", user }); }}>إعادة ضبط</button>}
      <button type="button" disabled={!writable} onClick={() => { setError(""); setConflict(false);
        setConfirmation({ kind: "delete", user }); }}>
        {user.active ? "تعطيل أو حذف" : "حذف إن أمكن"}</button>
    </div> },
  ];
  return <section className="users-page" aria-labelledby="users-title">
    <div className="users-heading">
      <div><p className="eyebrow">الإدارة المحلية</p><h1 id="users-title" tabIndex={-1}
        data-dialog-focus-fallback>المستخدمون</h1>
        <p>إنشاء حسابات الموظفين وتوزيع أكثر من دور مع حفظ السجل التاريخي.</p></div>
      <div className="users-heading__actions">
        <button className="users-button" disabled={!roles.data || !writable} onClick={() => {
          setError(""); setConflict(false); setEditor({ original: null, username: "", displayName: "",
            active: true, roleIds: [] });
        }}>إضافة مستخدم</button>
      </div>
    </div>
    {notice && <p className="users-notice" role="status">{notice}</p>}
    {error && !editor && <p className="users-error" role="alert">{error}</p>}
    <SearchFilter label="بحث باسم المستخدم أو اسم العرض" value={filters.searchInput}
      onChange={filters.setSearchInput} onSubmit={filters.submitSearch}
      onClear={filters.clearSearch} />
    {roles.isError && <p className="users-error" role="alert">{message(roles.error)}</p>}
    <PaginatedTable caption="قائمة المستخدمين" columns={columns} pageData={staff.data}
      page={filters.page} size={filters.size} pending={staff.isPending} error={staff.error}
      onRetry={() => { void staff.refetch(); }} onPageChange={filters.setPage}
      onSizeChange={filters.setSize} rowKey={(user) => user.id}
      emptyMessage="لا يوجد مستخدمون مطابقون." className="users-table" />
    {editor && <EditorPanel editor={editor} roles={roles.data ?? []} busy={busy} writable={writable} error={error}
      conflict={conflict} onChange={setEditor}
      onClose={() => { setEditor(null); setError(""); setConflict(false); }}
      onSave={save} onRefresh={refreshAfterConflict} />}
    {confirmation && <ConfirmationDialog
      title={confirmation.kind === "reset" ? "تأكيد إعادة الضبط" : "تأكيد تعطيل أو حذف الحساب"}
      confirmLabel="تأكيد العملية" busy={busy} confirmDisabled={conflict || !writable}
      error={conflict ? null : error}
      destructive={confirmation.kind === "delete"}
      onCancel={() => { setConfirmation(null); setError(""); setConflict(false); }} onConfirm={confirm}>
      <p>{confirmation.kind === "reset"
        ? `ستُلغى جلسات ${confirmation.user.displayName} وتُصدر كلمة مرور مؤقتة تُعرض مرة واحدة.`
        : `إذا كان حساب ${confirmation.user.displayName} مرتبطاً بسجلات محفوظة فسيُعطّل دون حذفها. وإلا قد يُحذف نهائياً.`}</p>
      {conflict && <ConflictNotice message={error} onRefresh={refreshAfterConflict} />}
    </ConfirmationDialog>}
    {secret && <ManagedDialog titleId="users-secret-title">
      <h2 id="users-secret-title">كلمة مرور مؤقتة لمرة واحدة</h2>
      <p>سلّمها إلى <LtrValue>{secret.username}</LtrValue> عبر وسيلة محلية آمنة. لن يمكن عرضها ثانية بعد الإغلاق.</p>
      <code className="users-secret" dir="ltr">{secret.password}</code>
      <p className="users-hint">تنتهي الصلاحية: <LtrValue>{formatRiyadhDateTime(secret.expiresAt)}</LtrValue>. يجب تغييرها عند أول دخول.</p>
      <div className="users-dialog__actions">
        <button className="users-button users-button--quiet" onClick={async () => {
          try { await navigator.clipboard.writeText(secret.password); setNotice("نُسخت الكلمة المؤقتة."); }
          catch { setNotice("تعذر النسخ؛ انسخ الكلمة يدوياً."); }
        }}>نسخ</button>
        <button className="users-button" onClick={() => setSecret(null)}>فهمت، إغلاق</button>
      </div>
    </ManagedDialog>}
  </section>;
}
