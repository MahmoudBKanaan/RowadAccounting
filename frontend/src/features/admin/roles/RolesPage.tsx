import { useState, type FormEvent } from "react";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "../../../app/SessionProvider";
import { ApiError } from "../../../shared/api/client";
import { uncertainMutationFailure } from "../../../shared/api/commands";
import { useConnectionState } from "../../../shared/api/connection";
import { ConflictNotice } from "../../../shared/components/ConflictNotice";
import { ConnectionBanner } from "../../../shared/components/ConnectionBanner";
import { TextAreaField, TextField } from "../../../shared/forms/Fields";
import { ManagedDialog } from "../../../shared/forms/ManagedDialog";
import { createRole, deleteRole, listPermissions, listRoles, updateRole,
  type Permission, type Role } from "./api";
import "../users/users.css";
import "./roles.css";

type Editor = { original: Role | null; code: string; nameAr: string;
  descriptionAr: string; permissionKeys: string[] };

function message(error: unknown): string {
  return error instanceof Error ? error.message : "تعذر إكمال العملية. حاول مرة أخرى.";
}

function EditorDialog({ editor, permissions, busy, writable, conflict, error,
  onChange, onClose, onSave, onRefresh }:
  { editor: Editor; permissions: Permission[]; busy: boolean; writable: boolean;
    conflict: boolean; error: string; onChange: (value: Editor) => void;
    onClose: () => void; onSave: () => void; onRefresh: () => void }) {
  function toggle(key: string) {
    onChange({ ...editor, permissionKeys: editor.permissionKeys.includes(key)
      ? editor.permissionKeys.filter((item) => item !== key) : [...editor.permissionKeys, key] });
  }
  const manager = editor.original?.protectedRole ?? false;
  return <ManagedDialog titleId="roles-editor-title" className="users-dialog roles-dialog"
    onEscape={onClose} busy={busy}>
    <div className="users-dialog__heading">
      <h2 id="roles-editor-title">{editor.original ? "تعديل الدور" : "إنشاء دور"}</h2>
      <button type="button" className="users-text-button" onClick={onClose}>إغلاق</button>
    </div>
    <form className="users-form" noValidate onSubmit={(event: FormEvent) => { event.preventDefault(); onSave(); }}>
      <ConnectionBanner />
      <label>رمز الدور الثابت<input dir="ltr" value={editor.code} required minLength={3} maxLength={64}
        pattern="[A-Z][A-Z0-9_]{2,63}" disabled={Boolean(editor.original)}
        onChange={(event) => onChange({ ...editor, code: event.target.value.toUpperCase() })} /></label>
      <p className="users-hint">٣–٦٤ حرفاً إنجليزياً كبيراً أو رقماً أو _. لا يتغير الرمز بعد الإنشاء.</p>
      <TextField label="اسم الدور بالعربية" value={editor.nameAr}
        onChange={(value) => onChange({ ...editor, nameAr: value })} />
      <TextAreaField label="الوصف" optional value={editor.descriptionAr} rows={3}
        onChange={(value) => onChange({ ...editor, descriptionAr: value })} />
      <fieldset className="users-roles roles-permissions">
        <legend>الصلاحيات المنفذة <span>لا تُنشأ صلاحيات جديدة من هذا النموذج</span></legend>
        {permissions.map((permission) => {
          const requiredManager = manager && ["users.manage", "roles.manage"].includes(permission.key);
          const managerOnly = !manager && ["refunds.confirm", "orders.review",
            "complaints.read"].includes(permission.key);
          return <label key={permission.key} className="users-role-option">
            <input type="checkbox" checked={editor.permissionKeys.includes(permission.key)}
              disabled={requiredManager || managerOnly}
              onChange={() => toggle(permission.key)} />
            <span><strong>{permission.nameAr}</strong><small dir="ltr">{permission.key}</small></span>
            {permission.protectedScope && <small>محمي</small>}
          </label>;
        })}
      </fieldset>
      <p className="users-hint">الاسترداد ومراجعة أسعار الطلبات وعرض الشكاوى محصورة بدور المدير المحمي. نسخ صلاحيات إدارة المستخدمين أو الأدوار لا يمنحها لغير المدير.</p>
      {error && (conflict ? <ConflictNotice message={error} onRefresh={onRefresh} />
        : <p className="users-error" role="alert">{error}</p>)}
      <div className="users-dialog__actions">
        <button type="button" className="users-button users-button--quiet" onClick={onClose}>إلغاء</button>
        <button className="users-button" disabled={busy || !writable || conflict}>
          {busy ? "جارٍ الحفظ…" : "حفظ الدور"}</button>
      </div>
    </form>
  </ManagedDialog>;
}

export function RolesPage() {
  const { me } = useSession();
  const writable = useConnectionState() === "online";
  const [editor, setEditor] = useState<Editor | null>(null);
  const [deleting, setDeleting] = useState<Role | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [notice, setNotice] = useState("");

  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: listRoles, enabled: Boolean(me) });
  const permissions = useQuery({ queryKey: ["admin-permissions"],
    queryFn: listPermissions, enabled: Boolean(me) });

  async function save() {
    if (!editor) return;
    setBusy(true); setError(""); setConflict(false); setNotice("");
    try {
      const data = { nameAr: editor.nameAr, descriptionAr: editor.descriptionAr,
        permissionKeys: editor.permissionKeys };
      if (editor.original) await updateRole(editor.original, data);
      else await createRole({ code: editor.code, ...data });
      setEditor(null); setNotice("حُفظ الدور وصلاحياته.");
      await roles.refetch();
    } catch (failure) {
      const uncertain = uncertainMutationFailure(failure);
      setError(uncertain
        ? "قد يكون الطلب قد نُفّذ رغم فقد الرد. لا تعِد إرساله؛ افحص قائمة الأدوار بعد عودة الاتصال."
        : message(failure));
      setConflict(uncertain || (failure instanceof ApiError && failure.status === 409));
    }
    finally { setBusy(false); }
  }

  async function confirmDelete() {
    if (!deleting) return;
    setBusy(true); setError(""); setConflict(false); setNotice("");
    try { await deleteRole(deleting); setDeleting(null); setNotice("حُذف الدور غير المعيّن.");
      await roles.refetch(); }
    catch (failure) {
      const uncertain = uncertainMutationFailure(failure);
      setError(uncertain
        ? "قد يكون الحذف قد نُفّذ رغم فقد الرد. افحص قائمة الأدوار قبل اتخاذ إجراء جديد."
        : message(failure));
      setConflict(uncertain || (failure instanceof ApiError && failure.status === 409));
    }
    finally { setBusy(false); }
  }

  return <section className="users-page" aria-labelledby="roles-title">
    <div className="users-heading"><div><p className="eyebrow">الإدارة المحلية</p>
      <h1 id="roles-title" tabIndex={-1} data-dialog-focus-fallback>الأدوار والصلاحيات</h1>
      <p>صلاحيات صريحة للأدوار الأربعة الأساسية وأي دور مخصص جديد.</p></div>
      <div className="users-heading__actions">
        <button className="users-button" disabled={!permissions.data || !writable} onClick={() => {
          setError(""); setConflict(false); setEditor({ original: null, code: "", nameAr: "",
            descriptionAr: "", permissionKeys: [] });
        }}>إنشاء دور</button>
      </div></div>
    {notice && <p className="users-notice" role="status">{notice}</p>}
    {error && !editor && !deleting && <p className="users-error" role="alert">{error}</p>}
    {roles.isError && <p className="users-error" role="alert">{message(roles.error)}</p>}
    {permissions.isError && <p className="users-error" role="alert">{message(permissions.error)}</p>}
    {roles.isPending ? <p className="users-panel">جارٍ تحميل الأدوار…</p>
      : <div className="roles-grid">{roles.data?.map((role) => <article className="roles-card" key={role.id}>
        <div className="roles-card__top"><h2>{role.nameAr}</h2>
          {role.protectedRole && <span className="roles-protected">دور محمي</span>}</div>
        <code dir="ltr">{role.code}</code>
        <p>{role.descriptionAr || "لا يوجد وصف."}</p>
        <p className="roles-card__meta">المستخدمون: {role.assignedUsers} · الصلاحيات: {role.permissionKeys.length}</p>
        <div className="roles-card__actions">
          <button type="button" disabled={!writable} onClick={() => { setError(""); setConflict(false); setEditor({ original: role,
            code: role.code, nameAr: role.nameAr, descriptionAr: role.descriptionAr,
            permissionKeys: [...role.permissionKeys] }); }}>تعديل</button>
          {!role.protectedRole && <button type="button" disabled={role.assignedUsers > 0 || !writable}
            title={role.assignedUsers > 0 ? "أزل تعيين الدور من المستخدمين أولاً" : undefined}
            onClick={() => { setError(""); setConflict(false); setDeleting(role); }}>حذف</button>}
        </div>
      </article>)}</div>}
    {editor && <EditorDialog editor={editor} permissions={permissions.data ?? []} busy={busy}
      writable={writable} conflict={conflict} error={error} onChange={setEditor}
      onClose={() => { setEditor(null); setError(""); setConflict(false); }}
      onSave={save} onRefresh={() => { setEditor(null); setError(""); setConflict(false);
        void roles.refetch(); }} />}
    {deleting && <ManagedDialog titleId="roles-delete-title" busy={busy}
      onEscape={() => { setDeleting(null); setError(""); setConflict(false); }}>
      <h2 id="roles-delete-title">تأكيد حذف الدور</h2>
      <p>سيُحذف {deleting.nameAr} نهائياً إذا لم يعد معيّناً لأي مستخدم.</p>
      {error && (conflict ? <ConflictNotice message={error} onRefresh={() => {
        setDeleting(null); setError(""); setConflict(false); void roles.refetch(); }} />
        : <p className="users-error" role="alert">{error}</p>)}
      <div className="users-dialog__actions">
        <button className="users-button users-button--quiet" disabled={busy}
          onClick={() => { setDeleting(null); setError(""); }}>إلغاء</button>
        <button className="users-button users-button--danger" disabled={busy || !writable || conflict}
          onClick={confirmDelete}>{busy ? "جارٍ الحذف…" : "تأكيد الحذف"}</button>
      </div>
    </ManagedDialog>}
  </section>;
}
