import { useEffect, useId, useRef, useState, type KeyboardEvent } from "react";

type Option = { value: string; label: string };

type Props = {
  label: string; placeholder: string; value: string; options: Option[];
  disabled?: boolean; error?: string;
  onChange: (value: string) => void;
};

export function OrderCatalogSelect({ label, placeholder, value, options,
  disabled = false, error, onChange }: Props) {
  const [open, setOpen] = useState(false);
  const [focusIndex, setFocusIndex] = useState(0);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const list = useRef<HTMLDivElement>(null);
  const id = useId();
  const selected = options.find((option) => option.value === value);

  useEffect(() => {
    if (!open) return;
    const closeOutside = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener("pointerdown", closeOutside);
    return () => document.removeEventListener("pointerdown", closeOutside);
  }, [open]);

  useEffect(() => {
    if (!open) return;
    list.current?.querySelectorAll<HTMLButtonElement>("[role='option']")[focusIndex]?.focus();
  }, [open, focusIndex]);

  function openList(index = Math.max(0, options.findIndex((option) => option.value === value))) {
    if (disabled || options.length === 0) return;
    setFocusIndex(index);
    setOpen(true);
  }

  function choose(next: string) {
    onChange(next);
    setOpen(false);
    trigger.current?.focus();
  }

  function onOptionKeyDown(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      setFocusIndex((index + (event.key === "ArrowDown" ? 1 : -1) + options.length)
        % options.length);
    } else if (event.key === "Home" || event.key === "End") {
      event.preventDefault();
      setFocusIndex(event.key === "Home" ? 0 : options.length - 1);
    } else if (event.key === "Escape") {
      event.preventDefault();
      setOpen(false);
      trigger.current?.focus();
    } else if (event.key === "Tab") {
      setOpen(false);
    }
  }

  return <div className="order-catalog-select" ref={root}>
    <span className="order-catalog-select__label" id={`${id}-label`}>{label}</span>
    <button ref={trigger} type="button" className="order-catalog-select__trigger"
      disabled={disabled} aria-labelledby={`${id}-label ${id}-value`}
      aria-haspopup="listbox" aria-expanded={open} aria-controls={`${id}-list`}
      aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-error` : undefined}
      onClick={() => open ? setOpen(false) : openList()}
      onKeyDown={(event) => {
        if (event.key === "ArrowDown" || event.key === "ArrowUp") {
          event.preventDefault();
          openList(event.key === "ArrowUp" ? options.length - 1 : 0);
        }
      }}>
      <span id={`${id}-value`} className={`order-catalog-select__value${selected
        ? "" : " order-catalog-select__placeholder"}`}>
        {selected?.label ?? placeholder}</span>
      <span className="order-catalog-select__chevron" aria-hidden="true">
        <svg viewBox="0 0 24 24" focusable="false">
          <path d="m6 9 6 6 6-6" />
        </svg>
      </span>
    </button>
    {open && <div ref={list} id={`${id}-list`} className="order-catalog-select__list"
      role="listbox" aria-labelledby={`${id}-label`}>
      {options.map((option, index) => <button key={option.value} type="button"
        role="option" aria-selected={option.value === value} tabIndex={-1}
        className="order-catalog-select__option"
        onClick={() => choose(option.value)}
        onKeyDown={(event) => onOptionKeyDown(event, index)}>
        {option.label}
      </button>)}
    </div>}
    {error && <span id={`${id}-error`} className="field__error" role="alert">{error}</span>}
  </div>;
}
