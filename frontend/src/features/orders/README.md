# Orders feature boundary

The optional `/orders/preview` page remains calculation-only. The connected
`/orders/new` and `/orders/:id/edit` editor uses multiple catalog lines,
required customer name and mobile for both receipt types, company billing details,
notes and catalog/manual pricing. It shows confirmed
server-preview totals for the exact current input before saving. Existing draft
lines retain their historical snapshots instead of silently using current
catalog values. The backend recalculates at commit.

The backend now creates, reads, updates and permanently deletes eligible
draft orders. `/orders` displays server-scoped, searchable and paginated real
order summaries with financial state and a separate invoice-issued flag.
`/orders/:id` displays saved buyer, creator, dates, line snapshots and totals.
Edit and Arabic irreversible-delete controls appear only when the backend
action hints permit them on a pending, unissued order; the API independently
rechecks ownership, version and state. Invoice issuance is a separate
permission-scoped command with an irreversible Arabic confirmation and saved
server totals. It keeps one in-memory idempotency key across an uncertain
response and refreshes the frozen order. Printing only opens the existing
authenticated PDF when its render status is READY. Cashiers can confirm the
complete saved amount of a pending order; protected managers can mark the
original full payment refunded with an optional note. The Arabic dialogs make
clear that the underlying money movement happens outside this app. Both
commands retain their idempotency key while reconciling an uncertain response,
then refresh the saved status, actor, time and amounts. Receipt printing uses
only the existing ready PDF and current document permission. Create uses a
retained idempotency key for uncertain-response reconciliation; edit uses the
current `If-Match` version and is not blindly retried. Test fixture prices are
not live prices.

Boundary tests under `backend/src/test/java/com/rowad/orders` and
`tests/e2e/orders.spec.ts` use disposable PostgreSQL/HTTPS to compare previews
with saved line and order values, verify required mobile/name handling,
concurrent creates, non-reused sequence gaps, and direct API tampering denial.
The real invoice, payment and refund routes have separate integration coverage;
final production PDF/report parity remains a release gate.
