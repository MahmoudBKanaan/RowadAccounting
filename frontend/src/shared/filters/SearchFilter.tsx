import { useId, type FormEvent } from "react";
import "./filters.css";

export function SearchFilter({ label, value, onChange, onSubmit, onClear }:
  { label: string; value: string; onChange: (value: string) => void;
    onSubmit: () => void; onClear: () => void }) {
  const id = useId();
  return <form className="list-search" role="search" onSubmit={(event: FormEvent) => {
    event.preventDefault(); onSubmit();
  }}>
    <label htmlFor={id}>{label}</label>
    <div className="list-search__controls">
      <input id={id} type="text" role="searchbox" inputMode="search" value={value} maxLength={200}
        onChange={(event) => onChange(event.target.value)} />
      {value && <button type="button" className="list-search__clear" onClick={onClear}>مسح</button>}
      <button type="submit">بحث</button>
    </div>
  </form>;
}

export function FilterSelect({ label, value, options, onChange }:
  { label: string; value: string; options: readonly { value: string; label: string }[];
    onChange: (value: string) => void }) {
  const id = useId();
  return <label className="list-filter-select" htmlFor={id}>
    <span>{label}</span><select id={id} value={value}
      onChange={(event) => onChange(event.target.value)}>
      <option value="">الكل</option>
      {options.map((option) => <option key={option.value} value={option.value}>{option.label}</option>)}
    </select>
  </label>;
}
