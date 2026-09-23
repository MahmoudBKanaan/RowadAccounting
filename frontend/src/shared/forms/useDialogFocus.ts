import { useEffect, useRef } from "react";

const FOCUSABLE = "a[href], button:not(:disabled), input:not(:disabled), "
  + "select:not(:disabled), textarea:not(:disabled), [tabindex]:not([tabindex='-1'])";

/** Keep keyboard focus inside a modal and restore it to its opener on close. */
export function useDialogFocus<T extends HTMLElement>(onEscape?: () => void, busy = false) {
  const dialogRef = useRef<T>(null);
  const escapeRef = useRef(onEscape);
  const busyRef = useRef(busy);
  escapeRef.current = onEscape;
  busyRef.current = busy;

  useEffect(() => {
    const previous = document.activeElement instanceof HTMLElement
      ? document.activeElement : null;
    const dialog = dialogRef.current;
    const focusable = () => Array.from(dialog?.querySelectorAll<HTMLElement>(FOCUSABLE) ?? [])
      .filter((element) => !element.hidden && element.getAttribute("aria-hidden") !== "true");
    (focusable()[0] ?? dialog)?.focus();

    function onKeyDown(event: KeyboardEvent) {
      if (!dialog) return;
      if (event.key === "Escape" && escapeRef.current && !busyRef.current) {
        event.preventDefault();
        escapeRef.current();
        return;
      }
      if (event.key !== "Tab") return;
      const options = focusable();
      if (!options.length) { event.preventDefault(); dialog.focus(); return; }
      const first = options[0];
      const last = options[options.length - 1];
      if (!dialog.contains(document.activeElement)) {
        (event.shiftKey ? last : first).focus(); event.preventDefault();
      } else if (event.shiftKey && document.activeElement === first) {
        last.focus(); event.preventDefault();
      } else if (!event.shiftKey && document.activeElement === last) {
        first.focus(); event.preventDefault();
      }
    }
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("keydown", onKeyDown);
      if (previous?.isConnected) previous.focus();
      else document.querySelector<HTMLElement>("[data-dialog-focus-fallback]")?.focus();
    };
  }, []);
  return dialogRef;
}
