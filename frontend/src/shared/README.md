# Shared frontend code

`forms/Fields.tsx` provides Arabic text, textarea, select, exact-decimal and
mobile controls with optional markers and accessible validation messages.
`forms/ConfirmationDialog.tsx` supplies a reusable confirmation surface.
`forms/validation.ts` keeps the Arabic Zod helpers. These controls do not
replace backend validation or financial calculations.

`format/digits.ts` normalizes Arabic-Indic/Persian digits only at numeric input
boundaries. `format/phone.ts` maps a blank optional mobile to null, validates
the KB ten-digit pattern and formats display as `05x xxx xxxx`.
`format/money.ts` accepts the Arabic decimal separator in decimal entry,
validates decimal text and groups exact server-supplied
strings without `Number`/floating-point conversion. `format/dates.ts` fixes
the Riyadh time zone, Gregorian calendar and Latin numeric display.
`format/identifiers.tsx` isolates order numbers, phones, paths, and SAR amounts
from surrounding RTL text; `format/orderNumber.ts` preserves all eight digits.

The initial shell imports local Almarai fonts and a local icon from
`public/assets/`. `api/client.ts` owns same-origin session requests, in-memory
CSRF refresh and explicit background-activity marking. Order/payment commands
are not implemented by this shared presentation layer.

`filters/` stores page, size and search in the URL, debounces search and
allowlists any additional filter names. `tables/` validates the server page
shape and renders Arabic loading, empty, error and conflict states with
pagination from server totals. `components/StatusBadge.tsx` pairs Arabic
status text with an icon. `components/DetailPanels.tsx` provides summary,
detail, attachment, read-only and backend-action-availability surfaces;
the command API must still authorize every action. The staff administration
screen consumes the list layer now. Order/task detail integration follows
when their scoped APIs exist.

`api/commands.ts` creates one immutable, in-memory intent per business action.
It sends `Idempotency-Key`, attaches an exact quoted `If-Match` when supplied,
and offers explicit same-key reconciliation only for an uncertain response.
`api/connection.ts` observes local connectivity and the authenticated
maintenance flag. `components/ConnectionBanner.tsx` communicates read-only or
offline state and a user-triggered connection check. No command payload is
stored in localStorage/sessionStorage or queued for offline submission.

`forms/useDialogFocus.ts` and `forms/ManagedDialog.tsx` keep keyboard focus
inside app-owned modal dialogs and return it to the opener or a page fallback
on close. Auth forms use Arabic validation instead of browser constraint
bubbles. The custom searchbox has its own Arabic clear button and does not
depend on the native browser's search-clear label.
