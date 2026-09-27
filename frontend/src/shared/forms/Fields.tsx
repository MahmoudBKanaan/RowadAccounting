import { useId, useState, type ChangeEvent } from "react";
import { normalizeDigits } from "../format/digits";
import { normalizeDecimalInput, validateDecimalText } from "../format/money";
import { parseOptionalMobile } from "../format/phone";
import "./fields.css";

type FieldBase = { label: string; optional?: boolean; error?: string | null;
  disabled?: boolean; className?: string };

function FieldLabel({ label, optional }: Pick<FieldBase, "label" | "optional">) {
  return <span className="field__label">{label}
    {optional && <small className="field__optional">اختياري</small>}</span>;
}

export function ValidationMessage({ id, message }: { id?: string; message?: string | null }) {
  return message ? <span id={id} className="field__error" role="alert">{message}</span> : null;
}

type TextFieldProps = FieldBase & { value: string; onChange: (value: string) => void;
  maxLength?: number; autoComplete?: string; direction?: "ltr" | "rtl";
  placeholder?: string };

export function TextField({ label, optional, error, value, onChange, maxLength,
  autoComplete, direction, disabled, placeholder, className }: TextFieldProps) {
  const id = useId();
  return <label className={`field ${className ?? ""}`} htmlFor={id}>
    <FieldLabel label={label} optional={optional} />
    <input id={id} type="text" value={value} onChange={(event) => onChange(event.target.value)}
      maxLength={maxLength} autoComplete={autoComplete} dir={direction}
      disabled={disabled} placeholder={placeholder} required={!optional}
      aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-error` : undefined} />
    <ValidationMessage id={`${id}-error`} message={error} />
  </label>;
}

type TextAreaFieldProps = FieldBase & { value: string; onChange: (value: string) => void;
  maxLength?: number; rows?: number };

export function TextAreaField({ label, optional, error, value, onChange, maxLength,
  rows = 3, disabled, className }: TextAreaFieldProps) {
  const id = useId();
  return <label className={`field ${className ?? ""}`} htmlFor={id}>
    <FieldLabel label={label} optional={optional} />
    <textarea id={id} value={value} onChange={(event) => onChange(event.target.value)}
      maxLength={maxLength} rows={rows} disabled={disabled} required={!optional}
      aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-error` : undefined} />
    <ValidationMessage id={`${id}-error`} message={error} />
  </label>;
}

type SelectFieldProps = FieldBase & { value: string; onChange: (value: string) => void;
  options: readonly { value: string; label: string }[]; placeholder?: string | null };

export function SelectField({ label, optional, error, value, onChange, options,
  placeholder = "اختر قيمة", disabled, className }: SelectFieldProps) {
  const id = useId();
  return <label className={`field ${className ?? ""}`} htmlFor={id}>
    <FieldLabel label={label} optional={optional} />
    <select id={id} value={value} onChange={(event) => onChange(event.target.value)}
      disabled={disabled} required={!optional} aria-invalid={Boolean(error)}
      aria-describedby={error ? `${id}-error` : undefined}>
      {placeholder !== null && <option value="">{placeholder}</option>}
      {options.map((option) => <option key={option.value} value={option.value}>{option.label}</option>)}
    </select>
    <ValidationMessage id={`${id}-error`} message={error} />
  </label>;
}

type DecimalFieldProps = FieldBase & { value: string; onChange: (value: string) => void;
  scale: 2 | 3; positive?: boolean; placeholder?: string };

export function DecimalField({ label, optional, error, value, onChange, scale,
  positive = true, disabled, className, placeholder }: DecimalFieldProps) {
  const id = useId();
  const [touched, setTouched] = useState(false);
  const validation = error ?? (touched ? validateDecimalText(value, scale, !optional, positive) : null);
  return <label className={`field ${className ?? ""}`} htmlFor={id}>
    <FieldLabel label={label} optional={optional} />
    <input id={id} type="text" inputMode="decimal" dir="ltr" value={value}
      onChange={(event: ChangeEvent<HTMLInputElement>) => onChange(normalizeDecimalInput(event.target.value))}
      onBlur={() => setTouched(true)}
      disabled={disabled} required={!optional} placeholder={placeholder}
      aria-invalid={Boolean(validation)}
      aria-describedby={validation ? `${id}-error` : undefined} />
    <ValidationMessage id={`${id}-error`} message={validation} />
  </label>;
}

type MobileFieldProps = FieldBase & { value: string; onChange: (value: string) => void;
  placeholder?: string };

export function MobileField({ label, optional = true, error, value, onChange,
  disabled, className, placeholder = "05xxxxxxxx" }: MobileFieldProps) {
  const id = useId();
  const [touched, setTouched] = useState(false);
  let validation = error;
  if (!validation && touched && value) {
    try { parseOptionalMobile(value); }
    catch (failure) { validation = failure instanceof Error ? failure.message : "رقم جوال غير صالح"; }
  }
  return <label className={`field ${className ?? ""}`} htmlFor={id}>
    <FieldLabel label={label} optional={optional} />
    <input id={id} type="tel" inputMode="tel" dir="ltr" value={value} maxLength={10}
      onChange={(event) => onChange(normalizeDigits(event.target.value))}
      onBlur={() => setTouched(true)}
      disabled={disabled} required={!optional} placeholder={placeholder}
      aria-invalid={Boolean(validation)} aria-describedby={validation ? `${id}-error` : undefined} />
    <ValidationMessage id={`${id}-error`} message={validation} />
  </label>;
}
