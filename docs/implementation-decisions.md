# Rowad implementation decisions

## Authority and classification

- Requirements authority: `docs/KNOWLEDGE_BASE.md`, specification version 1.0 dated 20 September 2026.
- Archived requirements SHA-256: `ba60c4c2ec5803172f5eb7486e7a62812986de98a0e2aa81808ad4e16af62f07`.
- A **confirmed requirement** is an explicit project-owner requirement recorded by the knowledge base.
- A **default** is an implementation choice documented by the knowledge base to make the specification executable. It is adopted for implementation but is not represented as a confirmed project-owner decision.
- D01-D20 below are adopted unchanged as documented defaults. Any amendment requires a dated decision entry identifying the affected rule, the project-owner direction, and the related implementation/tests.

## Adopted knowledge-base defaults

| ID | Classification | Default decision | Reason / boundary |
| --- | --- | --- | --- |
| D01 | Default | Employees see their own orders and tasks. Cashiers see every order and task. Technicians see every task but no order financial data. | Preserves original ownership rules and the user's cashier clarification. |
| D02 | Default | Employees issue invoices for their own orders; cashiers may issue invoices for any order. Managers only print unless holding another role. | Invoice-issuance roles were not explicitly settled. Issuance never permits editing someone else's order. |
| D03 | Default | Content can be edited/deleted only while an order is pending payment **and** has no issued invoice, by its creator with the required permission. | Satisfies both the unpaid-only rule and the later invoice lock. |
| D04 | Default | Payment may be confirmed before or after invoice issuance. A paid order is immediately locked. | Keeps issue, print and payment separate; does not invent an invoice prerequisite. |
| D05 | Default | Manual pricing and preset order discounts are mutually exclusive. Manual mode exposes each line's VAT-inclusive unit price. | Interprets the user's “or enter the price manually.” |
| D06 | Default | Quantity has up to three decimal places. Pricing is unit price × quantity; no dimension calculator. | Allows square metres without adding production-estimation scope. |
| D07 | Default | The mockup is a reference showing the expected finished product, uploaded while the task is Created. It is not a post-completion proof upload. | The wording describes the appearance after completion; locking rules prevent employee uploads later. |
| D08 | Default | At least one design attachment is required. Mockups, description, production condition and application options are optional. | Keeps creation practical while ensuring there is production material. |
| D09 | Default | Application options are multi-select. Their values are copied into the task; they do not change any order price. | Orders and tasks are entirely separate. |
| D10 | Default | Maximum attachment size is exactly 20,000,000 bytes per file; maximum 10 files per task, uploaded separately. | Makes “20 MB” and request limits unambiguous. |
| D11 | Default | A4 portrait, normal browser print dialog, invoices and receipts only. No special printer integration. | The user declined additional printing requirements. |
| D12 | Default | User deletion becomes deactivation when records reference that user. Referenced catalog items are retired, not removed from history. | Prevents broken attribution and historical records. Unused records may be hard-deleted. |
| D13 | Default | Normal business deletion is permanent in the live application; no restore button or generic audit-history screen. | Reflects the user's rejection of recoverable deletion. Existing backup snapshots follow their retention policy. |
| D14 | Default | Live dashboard totals exclude refunded orders; date-range payment reports preserve payment and refund events on their actual dates. | Prevents historical totals from being silently rewritten or refunds counted twice. |
| D15 | Default | Gregorian dates, Riyadh time, SAR amounts displayed as ر.س, Latin digits for order identifiers and phone numbers. | Arabic-only text does not require changing technical identifiers or digit shapes. |
| D16 | Default | Daily backup starts at 03:00 Riyadh time; retain 14 daily, 8 weekly and 12 monthly snapshots. | Proposed operational settings, not user-specified retention. |
| D17 | Default | HTTPS with a locally issued certificate; one trusted local entry point. | LAN access alone is not an authentication or transport-security control. |
| D18 | Default | No compulsory refund reason; an optional note and a confirmation dialog. Failure reasons are mandatory. | Keeps refund marking a simple manager action as requested. |
| D19 | Default | The system manager role and at least one active manager are protected from removal. Refund authority cannot be granted outside the manager role. | Prevents administrative lockout and preserves the manager-only refund requirement. |
| D20 | Default | Starter catalog contains names/units but no invented prices; items start inactive until the manager supplies prices and activates them. | No business prices were provided. |

## Implementation defaults for unspecified details

The decisions in this section fill gaps that the knowledge base explicitly leaves unspecified. They are **implementation defaults**, not confirmed project-owner requirements and not amendments to D01-D20.

### I001 - Task display numbers

- Use a dedicated PostgreSQL sequence starting at 1, ending at 99,999,999, incrementing by 1, with `NO CYCLE`.
- Format the user-facing value as `T-` followed by eight ASCII digits, from `T-00000001` through `T-99999999`.
- Allocate only on task creation. Gaps are allowed and values are never reused or wrapped.
- Serialize the display number as a string. This does not change the mandatory order-number sequence, which remains exactly as specified by KB §6.4.

### I002 - Unspecified field limits

The complete field contract is in `docs/validation-contract.txt`. The implementation limits introduced here are:

| Field | Implementation default |
| --- | --- |
| Username | 3-64 Unicode code points after normalization. |
| User display name | 1-200 Unicode code points after trimming. |
| Optional customer name | Empty/null, or 1-200 Unicode code points after trimming. |
| Optional buyer VAT reference | Empty/null, or 1-30 normalized characters. |
| Optional buyer address | Empty/null, or 1-500 Unicode code points after trimming. |
| Catalog item Arabic name | 1-200 Unicode code points after trimming. |
| Catalog category Arabic name | 1-100 Unicode code points after trimming. |
| Catalog unit | 1-50 Unicode code points after trimming. |
| Optional order-line note | Empty/null, or 1-500 Unicode code points after trimming. |
| Optional refund note | Empty/null, or 1-1,000 Unicode code points after trimming. |
| Original attachment filename | 1-255 Unicode code points after filename sanitization, including the extension. |

The KB's stated limits remain unchanged: task title 1-200, description up to 5,000, conditions up to 2,000, and nonblank failure reason 1-2,000 characters; phone, money, quantity, line-count and attachment limits also remain authoritative.

### I003 - Username normalization

1. Trim Unicode whitespace, normalize Arabic-Indic and Persian digits to ASCII, apply Unicode NFKC, and lowercase with `Locale.ROOT`.
2. Allow Unicode letters, Unicode decimal digits, `.`, `_` and `-`; also allow a single `@` in an email-shaped login name with a dotted domain. The first and last character must be a letter or digit. Reject control/format characters, bidi overrides and whitespace inside the normalized username.
3. Validate the 3-64-code-point limit after normalization and enforce database uniqueness on `normalized_username`.
4. Preserve the originally accepted username separately for display. Authentication and uniqueness use only the normalized value.

### I004 - Catalog kind, categories and historical reporting

- Product-versus-service is the fixed enum `PRODUCT` / `SERVICE`, displayed as `منتج` / `خدمة`.
- Categories are manager-configurable records, not a database enum. Each has a UUID, immutable stable code, Arabic name, active flag and version. Manager-created records receive an opaque immutable code; users edit the Arabic name, not the code.
- Seed category codes and Arabic labels are:

| Stable code | Arabic label |
| --- | --- |
| `PRINTING` | الطباعة |
| `SIGNAGE` | اللوحات والواجهات |
| `PROMOTIONAL` | المنتجات الدعائية |
| `DESIGN` | التصميم والهوية |
| `FABRICATION` | التصنيع والقص |
| `INSTALLATION` | التركيب |
| `OTHER` | أخرى |

- Each saved order line snapshots the category UUID/code/Arabic label and the `PRODUCT`/`SERVICE` kind together with the existing item/unit/price snapshots.
- Historical product reports group and filter by the snapshotted category identity and display the snapshotted Arabic label. Renaming, reclassifying or retiring the live catalog item/category never rewrites historical lines or historical report groupings.
- A category filter selected by stable category identity includes historical snapshots of that identity. Retired categories remain selectable in historical-report filters but cannot be assigned to new catalog items.

### I005 - Safe archive policy for linked assets

- Archive upload is disabled by default. Deployment may deliberately enable `.zip` only for packaging linked design assets; other archive formats remain rejected.
- An enabled ZIP remains opaque storage. The server never extracts, previews, renders, executes or serves entries individually.
- Validate ZIP signature and central-directory structure without extraction. Reject encrypted or multi-disk ZIPs, malformed/truncated archives, nested archives, path traversal/absolute paths, duplicate normalized entry names, forbidden executable/script extensions and more than 1,000 entries.
- The outer file remains subject to the exact 20,000,000-byte per-file limit, checksum, random storage key, authenticated parent-task access, `Content-Disposition: attachment` and `X-Content-Type-Options: nosniff`.
- Enabling ZIP support requires explicit local configuration plus representative acceptance tests; it does not silently expand the normal design-file allowlist.

### I006 - Validation and duplicate-command responses

- Return **400 Bad Request** when the server cannot interpret the request contract: malformed JSON/multipart data, invalid UTF-8, wrong JSON value type, duplicate JSON keys, malformed UUID/date/query syntax, or a missing/invalid required protocol header such as `Idempotency-Key` or `If-Match`.
- Return **422 Unprocessable Content** when syntax and types are valid but a field/domain rule fails: required value blank, length/pattern/range violation, invalid enum value, disallowed cross-field combination, zero-value order, missing design attachment or another business-input validation failure that is not a current-state conflict.
- Preserve **409 Conflict** for stale versions, reused idempotency keys with a different request hash, uniqueness conflicts, invalid lifecycle transitions, concurrent-claim loss and commands that were already applied under a different key.
- The same idempotency key plus the same request hash replays the originally stored status, body and resource location without a second side effect. The same key plus a different hash returns 409.
- A repeated invoice-issue command under a different key returns 200 with the existing invoice, as explicitly required by the KB. Repeated payment, refund, task-start, task-complete or task-fail commands under a different key return 409 with the current resource reference and no new side effect.
- A new idempotency key for an order/task create request represents a new create command; it is not deduplicated by payload similarity.

### I007 - Last usable manager protection

- A usable manager is an active user assigned the protected system-manager role with a valid local credential. `must_change_password` does not make the account unusable because the forced-change flow remains available.
- The protected system-manager role always retains `users.manage` and `roles.manage`; attempts to remove either core grant are rejected with 409. Custom-role grants do not satisfy this protected administration invariant.
- User deactivation/deletion, protected-role removal, credential invalidation and relevant role/permission edits lock the manager-protection rows and evaluate the proposed post-change state in the same transaction. At least one usable manager must remain.
- The check applies when a manager edits their own account or grants as well as another manager's. Concurrent changes cannot each observe the same last manager and remove all administration access.
- This protection grants no universal order/task edit rights, technician takeover, report access, refund right beyond existing protected rules, or bypass of ownership/lifecycle guards.

### I008 - Frontend package manager for instruction 02.03

- This is an implementation/tooling choice, **not** a KB business requirement or
  a project-owner amendment to D01-D20. The KB requires exact compatible locks
  but does not select npm or pnpm. Instruction 02.03 explicitly names
  `package-lock.json`, so npm 11.17.0 and lockfile version 3 replace the earlier
  02.01 pnpm source lock. Two authoritative lockfiles are not retained.
- The retired pnpm lock remains recoverable from the 02.01 Git baseline and
  its historical evidence; it is no longer the current frontend build input.
- React Router, TanStack Query, React Hook Form, Zod and the Zod resolver use
  exact versions in `frontend/package.json`. Validation copy is explicitly
  Arabic. The development-only Vite proxy does not define production routing.
- No updated brand logo is invented. Only licensed local Almarai fonts and a
  generic informational icon are bundled until approved brand assets arrive.

### I009 - Bounded cached document PDFs for instruction 03.03

- This is an implementation/storage-safety default, **not** a KB-supplied byte
  limit or a confirmed project-owner requirement. Cached invoice and receipt
  PDFs are stored in PostgreSQL `bytea`, with a maximum of 10,000,000 bytes per
  document. The immutable issue-time snapshot remains authoritative if
  rendering fails or produces an oversized file; no second document is issued.
- The bound keeps these small business documents distinct from the KB's design
  uploads (up to 20,000,000 bytes per file), which never belong in invoice or
  receipt rows. Validate the cap against representative 100-line Arabic PDFs
  before release; revise it explicitly if legitimate documents exceed it.

### I010 - Task file metadata representation for instruction 03.04

- This is a technical implementation default, **not** a new confirmed business
  requirement. Final file storage keys, staging keys and temporary-upload
  tokens are separate opaque UUID values generated securely by later upload
  services; a UUID column shape alone does not prove randomness or file safety.
- A `file_object` row represents a finalized, verified file and cannot be
  inserted without positive bounded size, a lowercase SHA-256, uploader and
  verification time. Database attachment references use that row, not a
  staging key or temporary-upload token. Physical flush/move/checksum and
  cleanup behavior must be tested when the streaming upload service exists.
- The seven option definitions live in a configurable table with stable codes.
  A selected task option copies its current active Arabic label at insertion;
  later definition edits never rewrite that snapshot. Temporary uploads use
  explicit `STAGING`, `VERIFIED`, `CONSUMED`, `FAILED` and `EXPIRED` states and
  the KB's 24-hour expiry, with service-level transitions still to implement.

### I011 - Operational queue and lease representation for instruction 03.05

- These are technical schema defaults, **not** project-owner business-rule
  amendments. Document jobs use `PENDING`, `RUNNING`, `RETRY`, `SUCCEEDED` and
  `FAILED`; report jobs use `PENDING`, `RUNNING`, `RETRY`, `READY`, `FAILED` and
  `EXPIRED`. Worker claims carry an opaque token, worker ID, attempt count,
  claim time and lease expiry. The worker will set lease duration and retry
  backoff in later configuration; no unverified timing promise is made here.
- Event IDs increase by database sequence allocation; concurrent transaction
  commit order need not equal ID order. Events are scoped to an owner, user or
  role, with an optional JSON payload capped at 1,024 bytes. This size cap is
  an implementation privacy bound, not permission to put financial records or
  secrets in notifications. SSE authorization/replay and seven-day cleanup
  remain service work.
- Report filters are JSON objects capped at 16,384 bytes, and the requester,
  type, filters and `as_of` become immutable once queued. A READY artifact has
  a checksum, size, media type and opaque storage key and expires exactly 24
  hours after completion, as the KB requires. Report creation/download routes
  remain blocked until the owner resolves instruction 00.02.
- The singleton maintenance row has an explicit blocking flag, phase, owner,
  token, heartbeat and lease expiry. Expiry alone never clears a block; a
  controlled recovery must check the backup process first. Later services
  must actually consult this row before business writes.
- Idempotency records scope keys to actor and operation, retain request hash,
  result status/body/location, and expire no earlier than 24 hours after
  creation. Completed responses are immutable; 2xx through 5xx statuses can
  be retained for exact replay. This schema does not itself implement HTTP
  idempotency, retry handling or expiry cleanup.

### I012 - Business-number exhaustion response for instruction 03.06

- This is an implementation response choice, **not** a confirmed owner
  requirement: PostgreSQL sequence-limit SQLSTATE `2200H` maps to HTTP 409
  with a namespace-specific Arabic message and stable `*_NUMBER_EXHAUSTED`
  code. Other database failures are not misreported as exhaustion.
- The order API representation is a JSON **string** of exactly eight ASCII
  digits derived from the persisted `number_value`. Invoice, receipt and task
  allocations remain separate. A failed transaction or deleted draft never
  causes a number to be reused. The eventual create-command integration must
  allocate within the create transaction and only return the committed value.
- Recovery after an older backup is not an automatic `setval(MAX(...))`: an
  operator must reconcile each namespace with any previously allocated or
  printed number outside that backup before enabling new creation. A later
  recovery runbook and drill must verify this high-water check.

### I013 - Seed identity and provisional classification for instruction 03.09

- These are **implementation defaults, not confirmed owner requirements**. The
  four KB §5.1 roles use stable codes `EMPLOYEE`, `CASHIER`, `SYSTEM_MANAGER`
  and `TECHNICIAN`; only `SYSTEM_MANAGER` is protected. Deterministic seed
  UUIDs use separate `8100` role, `8200` permission, `8300` assignment and
  `8400` catalog namespaces. The `8400` final ordinal maps P001–P030.
- KB §5.2 gives 26 exact permission keys and Arabic labels, but no separate
  descriptions. Until approved copy is supplied, `description_ar` repeats
  `name_ar`. The protected scopes are only `refunds.confirm`, `users.manage`
  and `roles.manage`, as the source explicitly requires. Permission creation
  remains migration-managed, not a manager text-entry capability.
- The seeded role grants reproduce the KB §5.1 matrix. Cashier grants are
  explicit, not inherited. Manager report grants are common to both sides of
  the unresolved 00.02 rule; this seed **does not** authorize report routes,
  exports or non-manager delegation. Catalog/settings/operations delegation
  remains unresolved separately. No role gains edit-all or takeover rights.
- KB §23 supplies the 30 Arabic names, units and portfolio/proposed provenance,
  but not categories or product/service kinds. V11 maps them provisionally to
  the seven I004 categories as recorded in `docs/data-model.txt`. P005, P015,
  P025–P030 are classified `SERVICE`; the others are `PRODUCT`. These mappings
  are editable by the manager before activation, while every seed price stays
  NULL and every item stays inactive. No real price or approved classification
  is implied. Order lines later snapshot the category/kind at sale time.
- V2/V5 already seed the confirmed company identity and seven task options.
  V11 does not rewrite those rows during upgrade. The role/permission/catalog
  insert is a one-time migration, not recurring application initialization.

### I014 - API contract transport details for instruction 04.01

- These are **implementation defaults, not owner-confirmed business rules**.
  The common error has `code`, an Arabic `message`, `fieldErrors` and a
  server-generated opaque UUID `requestId`; inbound request IDs are ignored.
  Security-filter errors use the same body and `X-Request-Id` response header.
- Order list filters are `search`, `status`, `customerPhone`, `createdFrom`
  and `createdTo` (UTC ISO 8601), plus zero-based `page`, `size` and
  `sort=createdAt|number|status:asc|desc`. Search is limited to 200 code
  points, escaped as a bound LIKE value. Sort column names come only from a
  code enum. The KB supplies the page default 25/max 100; the filter and sort
  names are implementation choices, not new source requirements. Repository
  services must still impose authenticated ownership/all-scope predicates.
  Mobile filters and input validation accept the KB's supported Arabic/Persian
  digit shapes, but persistence services must normalize to ASCII before save.
- Required `Idempotency-Key` is 1–128 printable ASCII letters/digits with
  internal `.`, `_`, `:`, `-`; `If-Match` is a quoted nonnegative decimal
  version (for example `"0"`). Missing/malformed headers are 400; a valid
  stale version and a reused key with a different payload remain 409. These
  syntax limits are defaults because the KB does not specify exact grammar.
- Money responses are nonnegative exact two-decimal strings; quantity is an
  exact three-decimal string, positive and no more than 100000.000. Order
  numbers remain eight-character strings; timestamps use UTC `Z`. JSON
  duplicate keys, scalar coercion, unknown fields and trailing tokens are
  rejected instead of silently accepted.
- `docs/openapi.yaml` is generated JSON-in-YAML from the Java route catalog
  and record components. All 50 endpoint inventory operations are marked
  `planned` or `blocked-owner-decision`: an OpenAPI path is **not** an enabled
  controller. Report and disputed catalog/settings/operations routes stay
  blocked pending 00.02. Generic placeholder shapes on not-yet-implemented
  business routes must be replaced with exact DTOs and regenerated in their
  implementation steps, with the synchronization test kept passing.

### I015 - Authorization policy mechanics for instruction 04.02

- These are **implementation defaults, not owner-confirmed business rules**.
  A serializable, server-created `SessionActor` principal carries only the user
  UUID and `auth_version`. Every policy evaluation verifies the account is active and
  the session version is current, then reads the union of current role grants
  from PostgreSQL. Request bodies never supply an authoritative actor ID.
- The protected manager check requires membership in the protected
  `SYSTEM_MANAGER` role **and** the corresponding explicit grant. It does not
  create edit-all, technician takeover, or automatic report access.
- Stable action names `UPDATE`/`DELETE` for orders and
  `UPDATE`/`DELETE`/`START`/`COMPLETE`/`FAIL` for tasks accompany Arabic
  unavailable-action reasons. Missing grant/ownership/assignee is forbidden;
  stale versions and immutable/ineligible states conflict. UI action hints
  are advisory; transaction-mandatory command guards lock and recheck the
  current row before a later command service may mutate it.
- Order/task lists and detail, task-file references, and invoice/receipt
  references apply own/all predicates in SQL. An inaccessible UUID is 404;
  absence of the relevant read grant is 403. Report reads/exports are always
  denied pending the **owner decision 00.02**, even for a seeded manager.
  Catalog/settings/operations delegation remains unresolved too.
- No business controller, login flow, file streaming, document download or
  report route is enabled by this policy-layer step. Future services must
  call these checks inside their transactions and recheck access at downloads.

### I016 - Atomic command replay mechanics for instruction 04.03

- These are **implementation defaults, not owner-confirmed business rules**.
  `CommandOperation` owns the fixed namespaces for order/task create, invoice
  issue, payment, refund, task start, complete and fail. The backend, not a
  request parameter, selects an operation. Each namespace has a built-in
  minimum grant; refund additionally requires protected manager membership.
  A resource-specific authorization callback must recheck scope on every
  attempt, including exact replay.
- The canonical request hash is SHA-256 of validated, normalized command
  fields with sorted object keys, stable decimal values and order-preserved
  arrays. Non-create operations also include the target UUID automatically;
  callers must include every other semantic input in the normalized payload.
  Floating-point values and unsupported types are rejected rather than
  stringified ambiguously. The actor and operation separately scope the key.
- A single PostgreSQL transaction inserts the unique actor/operation/key
  claim, performs database-only business work (and durable events), then
  stores a successful 2xx resource/status/location/JSON result. A concurrent
  insert waits for the first transaction: after commit it replays the stored
  result; after rollback it may perform the command. Failure rolls back both
  the claim and business effect. A committed incomplete row is treated as a
  conflict requiring reconciliation, never as permission to repeat the work.
- Keys use the migration's **minimum 24-hour** retention constraint; no
  cleanup job is enabled yet, so records are currently retained longer.
  Later cleanup may remove only expired completed records, while business
  uniqueness/lifecycle constraints remain authoritative after expiry.
- `OrderRowLock` requires an existing transaction and an action-specific
  authorization callback for future invoice/payment/refund commands.
  `AtomicTaskClaimer` performs one guarded Created-to-InProgress update using
  the authenticated technician; a future start service must wrap it and its
  domain event in the idempotency transaction. Existing order/task edit
  policies continue to enforce `If-Match` versions under row lock.
- No HTTP/business create, invoice, payment, refund or task-close command is
  enabled by 04.03. Generic protocol tests using synthetic event effects do
  **not** establish those future commands' end-to-end acceptance criteria.

### I017 - Durable event delivery mechanics for instruction 04.04

- These are **implementation defaults, not owner-confirmed business rules**.
  V12 keeps `domain_event` as the immutable minimal business record and adds
  one `event_dispatch` row per event. A database trigger creates the dispatch
  row in the same transaction, including for direct inserts. Rolled-back
  business work leaves neither committed row. No Redis or broker is used.
- A PostgreSQL `FOR UPDATE SKIP LOCKED` claim takes at most 25 events per
  worker poll and grants a 30-second lease. Failed delivery retries with
  bounded exponential delay; an expired claim is reclaimable after process
  death. Delivery is **at least once**, not exactly once: a crash after a
  transport hand-off and before acknowledgement can repeat the same event ID.
  Client deduplication and replay must use that stable ID.
- Event payloads carry no amounts, document bytes, task text or user-facing
  detail. The writer accepts only named task/order event types and an opaque
  aggregate UUID/version plus recipient scope. For `ORDER_PAID` and
  `ORDER_REFUNDED`, that UUID denotes the order, not a payment/refund row.
  The event ID is an allocation sequence, not a proof of commit order.
- Recipient scope is a **candidate**, not an access grant. A future SSE
  gateway must recheck active authenticated session, live role membership,
  current own/all read permission and entity ownership on each send/replay.
  `EventRecipientPolicy` supplies the database-side check; unknown event
  types fail closed. No gateway is installed yet, so the scheduled worker
  does not claim events or mark them delivered until a real authenticated
  transport exists. Report access remains blocked under 00.02.
- Event cleanup, seven-day replay, Last-Event-ID, heartbeat and browser
  polling/SSE are Section 16 work. In particular, queue success does not
  prove client consumption and no placeholder transport is treated as one.

### I018 - Maintenance admission and local control for instruction 04.05

- These are **implementation defaults, not owner-confirmed business rules**.
  `BusinessMutationInterceptor.admit` obtains a PostgreSQL `FOR SHARE` lock
  on the durable singleton at the beginning of an existing business
  transaction. Maintenance `prepare` takes the conflicting update lock;
  it cannot commit its write block until already admitted transactions end.
  The currently implemented idempotent commands, atomic task claim and
  event writer call the shared gate. Future upload/finalization, order/task,
  file cleanup and PDF/report services must use it before side effects.
- Longer local operations use `LocalWorkRegistry` tickets across DB commits.
  The current event dispatcher is enrolled; future upload, finalization,
  file cleanup, document/report output and expiry workers must enroll before
  touching files or output. `prepare` moves to PREPARING, then `quiesce`
  reports QUIESCED only after active tickets drain. Reads and necessary
  session/control writes remain available. A 60-second drain timeout leaves
  the durable block in PREPARING, not a false ready state.
- The lease has a random token, recorded owner, five-minute expiry and
  heartbeat. A stale lease cannot be renewed or normally released and is
  **never automatically cleared** on startup or elapsed time. Controlled
  recovery requires the local operator to confirm no backup reader remains
  and provide a safe reason code; the app logs that code. Normal release
  likewise requires explicit reader-stopped confirmation while the token is
  still current.
- `LocalMaintenanceControl` is outside `/api/v1`, requires both connection
  ends to be container loopback and a separate 32+ character secret compared
  in constant time. If unconfigured it fails closed. Dev Nginx denies
  `/internal/`; production proxy must do the same. The host script will call
  it inside the app/maintenance container, without an app Docker-socket
  mount. No manager-facing maintenance command or public backup download is
  introduced.
- This is not a complete backup barrier yet: the future file/upload/render,
  report and expiry implementations must enroll, and the real host backup
  script, production proxy isolation and process-restart drill remain open.

### I019 - Local diagnostics, UTC and readiness for instruction 04.06

- These are **implementation defaults, not owner-confirmed business rules**.
  Application HTTP responses receive a fresh opaque server-generated request ID;
  an inbound ID is ignored. Its MDC value is removed after the request.
  Application failure logs use stable code/status, HTTP method, matched route
  **template**, exception class and SQLSTATE when available. They do not log
  request bodies, raw URLs, exception messages/stack traces, credentials,
  session tokens, design bytes or customer text.
- The host clock remains authoritative. Runtime PostgreSQL connections use
  UTC and Hibernate JDBC uses UTC; business timestamps remain `Instant` /
  `timestamptz`, with Riyadh presentation handled separately. A 20-second
  local monitor compares wall time with monotonic elapsed time and records
  backwards movement or a jump above two minutes; it also flags app/DB
  clock divergence above two minutes. Observations keep an in-process UTC
  high-water mark and warn locally, never editing historical timestamps.
  They are advisory pending a host clock/runbook decision; the in-memory
  anomaly record does not survive process restart.
- Internal business readiness is DOWN on database failure, migration failure
  or an active/unknown maintenance barrier; liveness stays independent.
  Health details are suppressed on the loopback-only management port.
  A separate secret-authenticated container-local summary reports sanitized
  readiness/clock/maintenance state. Backup and restore-test values are
  explicitly `NOT_CONFIGURED`/`NOT_TESTED`, not claimed successes. The
  manager-facing operations route remains blocked by the unresolved 00.02
  delegation conflict; this does not choose a protected-membership rule.
- Production app logging uses a local 10 MB active file with three retained
  archives and no external telemetry. The final protected log volume and
  web/database service rotation remain deployment work; tests currently
  exercise the non-production console profile and inspect source config.

### I020 - Initial manager credential implementation for instruction 05.01

- These are **implementation defaults, not owner-confirmed business rules**.
  BCrypt has an explicit cost of 12, measured at about 450-500 ms for one hash on
  this disposable build host on 22 September 2026. New passwords are 12-128
  UTF-16 characters and cannot consist only of whitespace. The target host
  must be measured before accepting this cost in production.
- The first manager is created only by a deliberate local `bootstrap-manager`
  command after migration V13. It reads the initial credential from an
  operator ACL-protected UTF-8 file below the local `ROWAD_SECRETS_DIR`, never
  from a command-line value or migration. The named file is deleted after
  successful commit; if deletion fails, the command reports that the account
  was created and requires manual removal of that exact file.
- An atomic singleton marker is consumed on the first successful bootstrap;
  upgrades containing any existing user mark the opportunity consumed.
  The command rejects a configured installation even if the marker is still
  unused. A temporary credential expires 24 hours after creation and must be
  replaced before ordinary work. Changing it rotates `auth_version`, revoking
  earlier sessions. An expired only-manager credential requires an explicitly
  approved local recovery path; bootstrap may not be reused.
- The generic Arabic bad-credential/expiry text is shared for failed initial
  credential changes. The 05.02 HTTP login/change-password routes now exist;
  real-host setup and the remaining role-management checks are still pending.

### I021 - Browser session and CSRF behavior for instruction 05.02

- These are **implementation defaults, not owner-confirmed business rules**.
  `SESSION` is the Spring Session JDBC cookie name. It is Secure, HttpOnly,
  SameSite=Lax and scoped to same-origin browser requests. The server stores
  only a serializable user ID/auth-version principal, not a password or client
  bearer token. Login rotates the session ID and clears the old CSRF token;
  password change invalidates the session and requires a new login.
- Spring Session's maximum inactive interval is 3600 seconds. A separate
  server-side `humanAt` timestamp enforces 60 minutes without human activity
  even if SSE or background polling touches the JDBC session. A `loginAt`
  timestamp enforces 12 hours absolute. Both are checked before CSRF and
  endpoint authorization. `/events`, notification URLs, `/auth/me`, and
  `/auth/csrf` never renew human activity. The shared API client marks other
  background refreshes `X-Rowad-Activity: background`; this marker can only
  shorten a session, not grant access. Normal non-background API use renews
  the human timer.
- CSRF uses a server-session token returned by `GET /api/v1/auth/csrf` and
  attached through `X-CSRF-TOKEN` to every browser mutation, including
  multipart. The client stores it only in tab memory and retries once after a
  CSRF-specific rejection. No auth token is written to localStorage. The
  container-local maintenance control is the sole separately authenticated
  CSRF exception and is absent from the LAN proxy.
- The HTTPS integration suite uses a one-day disposable self-signed certificate
  trusted only by its test client. This proves the endpoint/cookie behavior
  over TLS on loopback, not production certificate or LAN-host deployment.
  The SSE service is not implemented yet; its route remains closed. Tests
  exercise the session policy with requests to its future path, but actual
  long-running streams/reconnect and fallback polling need Section 16 tests.

### I022 - Login throttling, reset delivery and revocation for instruction 05.03

- These are **implementation defaults, not owner-confirmed business rules**.
  Login failures are tracked durably in PostgreSQL by separate SHA-256 hashes of
  normalized submitted username and client IP, without recording raw values.
  Five failures per username or 30 per IP within 15 minutes block subsequent
  attempts for 15 minutes; responses are generic in Arabic for existing and
  unknown accounts. A successful login clears only that username's bucket.
  The client IP comes from the immediate peer unless its exact address is in
  `rowad.security.trusted-proxy-addresses`; only then may `X-Real-IP` be used.
  The real Nginx proxy address must be configured and verified before launch.
- A protected manager with `users.manage` may reset another active account.
  The server generates a random 32-character temporary credential, returns it
  only in the authenticated local HTTPS response with `Cache-Control: no-store`,
  and stores only its BCrypt hash. It expires after one hour and may authenticate
  **once**; the resulting session may only change the password before work.
  If that first login response is lost, a manager must issue a new reset.
  Self-reset is refused; the existing change-password flow is used instead.
  The 24-hour initial bootstrap credential remains retryable until changed;
  it is not a reset credential. No shared recovery password or online recovery
  path is added.
- Credential change/reset, deactivation and role/grant edits increment a
  per-user `auth_version` in the same transaction. Every request checks active
  status and version before CSRF/route authorization. In-process long-lived
  responses must register a cancellation callback, which runs after commit.
  The actual SSE/download handlers remain unimplemented and closed, so their
  live-stream integration remains a separate Section 16/file-delivery gate.
- Routine deactivation or removal of task-execution grants is blocked while
  an InProgress task is assigned to that identity and returns task numbers.
  Emergency deactivation may bypass only that wait and never reassigns a task;
  it cannot disable the last usable manager. A compromised only-manager account
  needs an owner-approved local recovery decision, not a silent bypass.

### I023 - User administration commands for instruction 05.04

- These are **implementation defaults, not owner-confirmed business rules**.
  User creation and role assignment require protected manager membership plus
  `users.manage` and `roles.manage`; list, status and deletion require protected
  membership plus `users.manage`. The `GET /admin/roles` picker now uses
  protected manager membership plus `roles.manage`, as the full 05.05 role
  administration contract. There is no license/account-count limit.
- New accounts receive a random one-use temporary credential through the
  protected, no-store create response; no manager enters or views a stored
  password. A disabled account can be reactivated only with a newly issued
  one-use credential and forced change, never its old password. Reset of an
  active account continues to use the 05.03 protected endpoint.
- `PATCH` may edit username, display name, active state and role assignments
  together in one transaction. Omitted fields retain their values; an
  explicitly empty/duplicate role list is rejected. Username uniqueness uses
  I003 normalization; Arabic display names are supported, with 1-200 Unicode
  code points and control/format characters rejected. `If-Match` is required
  for patch/delete: malformed or missing is 400; stale is 409.
- `DELETE` checks the locked identity against every current historical FK
  relationship and the bootstrap marker. It truly deletes only an otherwise
  unused account; a referenced account is deactivated with attribution intact.
  Routine InProgress-assignee and last-manager protections still apply, so
  those unsafe requests return 409. The response is 204 for either allowed
  outcome, and the manager UI explains the possible outcomes before consent.
  Emergency compromise handling remains a separate internal procedure; no
  browser toggle silently bypasses the task restriction.

### I024 - Role administration details for instruction 05.05

- These are **implementation defaults, not owner-confirmed business rules**.
  A new custom role receives a stable immutable code of 3-64 uppercase ASCII
  letters, digits or underscores, starting with a letter. Its Arabic name is
  1-200 characters and description at most 1000; only these labels and the
  explicit grant set are editable. The protected flag is never browser-set.
- `GET /admin/permissions` returns only the exact 26 released KB keys and
  Arabic labels. A submitted key outside that fixed set is rejected even if a
  database row exists. New permission keys require a code/migration release,
  not an administrator-entered label. Seeded cashier grants stay explicit;
  there is no role inheritance.
- KB Appendix A D19 reserves refund authority to the manager role, so
  `refunds.confirm` cannot be assigned to a custom role. A custom role may
  hold the `users.manage` or `roles.manage` key, but these keys still fail
  protected user/role routes without actual `SYSTEM_MANAGER` membership.
  The protected manager role must retain both core admin grants. Other
  implemented non-protected grants may be delegated, subject to their
  independent record, lifecycle and report-rule guards.
- `PUT /admin/roles/{id}` replaces the Arabic labels and full grant set,
  requiring `If-Match`; a missing/malformed version is 400 and stale version
  is 409. A custom role can be deleted only when it has no user assignments;
  affected assignments must first be resolved through guarded user commands.
  Grant changes revoke sessions of assigned users. The protected role is
  never deletable, regardless of its displayed Arabic name.

### I025 - Shared administration safety for instruction 05.06

- These are **implementation details, not owner-confirmed new business
  rules**. All routine user deactivation, role-assignment and role-grant
  commands lock the protected `SYSTEM_MANAGER` role row inside their write
  transaction before target rows, then reauthorize the current session after
  the lock. A concurrently disabled/revoked manager cannot finish an already
  admitted administrator command using a stale pre-lock check.
- Last-usable-manager and final task-execution access are evaluated against
  the proposed post-change state while the shared lock is held. Grant edits
  lock affected user rows in stable order before checking their InProgress
  tasks. The later task-claim command must share its assignee's user-row lock
  to close the claim-versus-role-change race; no task-claim route exists yet.
- Arabic blocking feedback uses the task's approved display number as its
  staff-facing identifier. Routine changes cannot deactivate the assignee or
  remove either completion/failure power while any such task is InProgress.
  Emergency account revocation may leave the task assigned and blocked, as
  the KB explicitly allows; it never silently reassigns or grants takeover.
- A non-protected role with assignments is not deleted. Assignments must be
  resolved through guarded user-role commands first; role changes never
  rewrite the historically attributed user identity on tasks or documents.

### I026 - Shared account UI for instruction 05.07

- These are **implementation details, not owner-confirmed new business rules**.
  The session provider loads `/api/v1/auth/me` at startup and on focus/visibility
  or a five-minute background interval. A 401 clears in-memory CSRF, React
  query caches, registered unsaved-sensitive state, event/sound handles and
  protected blob URLs, then returns the user to Arabic login. A connection
  failure during initial load shows a retry view without exposing protected
  widgets.
- The shared API client tags in-flight requests with a session generation.
  A late 401 from a prior login/logout boundary cannot erase a newly
  established browser session.
- The `/auth/me` DTO now exposes a server-derived `protectedManager` boolean
  beside effective permission keys. It is presentation information for
  protected admin navigation; the backend still independently checks protected
  membership and grants on every admin command. Report navigation remains
  absent until the owner resolves instruction 00.02.
- Unimplemented order/task destinations may be named in navigation according
  to effective grants, but are disabled and have no client route. This does
  not imply their business endpoints or real-data use are ready.
- The integrated four-role browser fixture uses only the marked disposable
  PostgreSQL database and local HTTPS. Its predictable accounts and password
  are test-only and must never be copied into a live installation.

### I027 - Pending approved identity in instruction 06.01

- This is an **implementation detail, not an owner-confirmed brand change**.
  The archived KB contains the required Arabic vocabulary in §§3.2, 10.1
  and 12.1, but does not contain the referenced Appendix A. The interface
  dictionary uses those exact archived labels, including
  "الأدوار والصلاحيات" for the role-administration screen.
- KB §12.2's six hex values are UI-only design proposals. They are not
  numeric specifications for the official logo. The existing local Almarai
  files retain their bundled SIL OFL license; no runtime font CDN is used.
- LogoSpecs.pdf and approved updated Arabic artwork have not been supplied
  in the accessible project/attachment paths. Until approved originals are
  inventoried, the application renders a text-only "رواد" fallback, not an
  approximate monogram or the old Latin mark. Screen/print minimum-width
  CSS is preparatory; exact dot-height clear space and monochrome artwork
  remain unverified and 06.01 stays blocked.

### I028 - Shared numeric and date presentation in instruction 06.02

- These are **implementation details, not owner-confirmed new business
  rules**. Numeric input controls normalize Arabic-Indic/Persian digit
  glyphs; decimal fields also map the Arabic decimal separator to an ASCII
  dot. Text names and file extensions remain as entered. The optional
  mobile parser trims boundary whitespace, maps blank to null and rejects a
  supplied number unless it is exactly ten ASCII digits matching the KB
  pattern. Grouping spaces occur only in display, not stored values.
- Money display accepts exact two-decimal server strings and inserts grouping
  separators without binary floating-point conversion or browser totals.
  Decimal-entry precision is presentation validation; the backend remains
  authoritative for pricing, tax, discount, limits and final totals.
- Date display explicitly uses the Riyadh time zone, Gregorian calendar and
  Latin digits, independent of a browser's default locale/time zone. Business
  numbers remain eight-character strings, with LTR isolation for numeric or
  path fragments inside Arabic text. The order-entry round trip is deferred
  to the later order feature; this decision does not mark it complete.

### I029 - Shared list and action presentation in instruction 06.03

- These are **implementation details, not owner-confirmed new business
  rules**. List URLs use zero-based `page`, `size` and `search` parameters;
  size defaults to 25 and exposes 25/50/100, never above the KB maximum 100.
  Search updates the URL after 350 ms and resets page to zero. Navigation
  restores filters from the URL; server `totalElements` controls pagination.
- The shared query passes an AbortSignal so superseded requests do not replace
  newer results. A current 409 is a visible refresh/conflict state, not an
  automatic command replay. Detail actions default unavailable unless the
  scoped backend response explicitly permits them; the backend still enforces
  the command and object-read policies. No browser-side filtering is treated
  as authorization.
- Attachment presentation uses an authenticated download callback rather
  than generating unprotected file links. The shared detail primitives await
  later order/task API integration; no new edit, report or task-owner right is
  implied by this frontend work.

### I030 - Client command uncertainty and availability in instruction 06.04

- These are **implementation details, not owner-confirmed new business
  rules**. A browser command intent freezes the exact submitted JSON,
  operation and entity version with one random idempotency key. A second
  click cannot resubmit it. Only an explicit reconciliation replays an
  uncertain request with that same key/body; no automatic payment retry or
  alternate key is generated after a lost response.
- A command that did not reach the business fetch is labelled unsubmitted.
  Once dispatched, transport loss, a generic server failure or an unreadable
  success response is uncertain, never proof of failure. An explicit 409
  stale-version conflict requires a fresh read before a new intent. The
  precise LOCAL_MAINTENANCE 503 code means the server rejected admission.
- The authenticated identity response includes a boolean maintenance flag
  so every role can see read-only state without access to protected operator
  controls. The client checks it on focus and every 30 seconds as background
  activity; this does not extend a human session. Connection/maintenance
  detection disables mutation controls, but server-side admission remains
  authoritative. Draft text and pending payloads are never put into browser
  persistent storage or an offline queue. Logout/reload requires manual
  authoritative-record inspection for any still-uncertain command.
- Existing admin mutation routes have optimistic versions but no backend
  idempotency result contract. Their UI blocks a blind repeat after a lost
  response and prompts inspection; full same-key reconciliation is reserved
  for later business routes that actually use the backend command service.

### I031 - Route placeholders and dashboard disclosure in instruction 06.05

- These are **implementation details, not owner-confirmed new business
  rules**. Placeholder route access follows the existing explicit read,
  create and own-update grants, while actual object scope remains exclusively
  a future backend/API decision for each request. Protected manager membership
  is still required for user/role administration. A direct URL never adds an
  edit-all, task takeover or report capability.
- A home screen may show permitted navigation and an explicit unavailable
  message without querying unfinished summary APIs. It must not render a
  fabricated amount, count or queue. The seeded technician's task-focused
  view makes no financial request; multi-role accounts continue to follow
  the KB union-of-grants rule rather than an invented role precedence.
- The /reports, /catalog, /admin/company and /admin/operations paths are
  registered solely as blocked placeholders. Explicit grants may reveal the
  explanatory placeholder, but no business content, export or management API
  is released. This does not choose a side of the 00.02 protected-membership
  conflicts; navigation stays disabled until the project owner decides.

### I032 - Arabic control ownership and keyboard behavior in instruction 06.06

- These are **implementation details, not owner-confirmed new business
  rules**. App-owned forms suppress native constraint-validation bubbles and
  show Arabic messages from React/backend instead. Search uses an accessible
  text searchbox plus its own Arabic clear action to avoid a duplicate native
  clear affordance. Native browser password/autofill and print dialogs remain
  outside the app translation promise stated by the KB.
- App-owned modals trap Tab/Shift+Tab and restore focus to the opener, or to
  the page heading if that opener was removed by a completed action. Escape
  dismisses ordinary non-busy dialogs; the one-time credential dialog
  requires explicit closure so its secret is not accidentally lost.
- The current audit covers installed Edge and Chrome with en-US browser
  locale and the implemented controls only. Date pickers, upload UI, charts,
  app-owned print views and notification controls require re-audit when
  connected. No English fallback language feature is being introduced.

### I033 - Catalog route staging while authorization conflict remains open

This staging gate was superseded by owner decision 00.05 on 24 September 2026; the routes now require the explicit `catalog.manage` grant.

- This is an implementation staging choice, **not** a project-owner decision
  about management. `GET /catalog/items` exposes only active,
  positively priced items in active categories to authenticated order creators,
  catalog.manage grantees or protected managers. It does not leak catalog
  prices merely because a technician has task-read access.
  `includeInactive` and POST/PUT/DELETE administration endpoints are wired but
  fail closed through `CatalogManageAccess` until the 00.02 catalog rule is
  explicitly chosen and recorded. A `catalog.manage` grant alone is not taken
  as permission to resolve the conflict.
- Catalog command mechanics use the I002 field limits, I004 category/kind
  model, I006 422/409 split and D12/D20 seed/history protections. Tests may
  substitute a test-only access gate against disposable PostgreSQL to verify
  these mechanics; that override is never installed in the runtime app.
- No new catalog price or owner-supplied business value is inferred. P001-P030
  remain the exact inactive, unpriced migration seeds until deliberately edited.

### I034 - Catalog-version provenance on legacy order lines

- This is an implementation detail for 07.02, **not** a new owner rule. V15
  adds `catalog_version_snapshot` to order lines. It stays null on lines
  predating this migration because the original sale-time catalog version
  cannot be recovered from today's mutable item. New order commands must
  persist the version checked together with the price, category, name, kind
  and unit; a null legacy value never means that the present catalog version
  was verified at sale time.
- Snapshot acquisition shares row locks on the active catalog item and active
  category until the containing order transaction commits. Both observed
  version and VAT-inclusive price must still match; a changed item returns
  409 without changing an existing line. An explicit refresh is eligible
  only under the existing own/pending/unissued/current-version order guard.
  The future order-update command must recalculate and persist totals in one
  transaction; no standalone refresh route or silent background rewrite is
  added now.
- Historical report grouping remains based on snapshotted category identity
  and label as I004 records. The live category/item is not used to relabel
  past lines. This does not settle report authorization under 00.02.

### I035 - Catalog editor read transport (07.03)

- This is a technical UI/API detail, **not** owner confirmation of catalog
  delegation. The editor obtains currently active category UUIDs and Arabic
  names from authenticated `GET /api/v1/catalog/categories`, rather than
  freezing the seven seed categories into the browser. A principal needs
  order-create authority, a catalog-management grant, or protected manager
  membership to read this non-price list.
- `GET /api/v1/catalog/items?status=active|inactive|all` applies status and
  search on the server before pagination; omitted status preserves the
  existing active-selectable default. Inactive/all access still calls the
  fail-closed 00.02 management guard. The browser first probes `all` and
  withholds editor controls on 403. This changes no source business price,
  protected-membership rule or historical snapshot policy.
- Catalog create/edit/delete requests carry the current entity version for
  edits and retirement. Following a 409 or uncertain transport response, the
  editor disables resubmission until a fresh list is obtained; it does not
  infer that an unacknowledged operation failed.

### I036 - Company settings transport and issue-time copy (07.04)

- This is a technical validation/snapshot default, **not** project-owner
  approval of a new company address, contacts, logo or settings delegation.
  The V2 singleton retains the exact Appendix A identity and `صاحية اللبن`.
  Blank optional phone/email/website values remain SQL NULL and JSON null;
  no old portfolio contacts are imported. Currency `SAR` and time zone
  `Asia/Riyadh` are fixed presentation values, not user-editable fields.
- A settings PUT requires a quoted current `If-Match` version. It may edit
  legal name, CR, VAT, address and optional contacts but cannot silently
  switch the approved logo; logo assets have their separate future workflow.
  Required text uses the existing table lengths and safe-text checks. CR/VAT
  accept 1–30 ASCII digits without inventing a new statutory identifier
  length; optional contact text is trimmed, length-limited and format-checked
  (phone characters, email shape, HTTP(S) website without credentials).
  These checks are implementation defaults and can be amended with an
  explicit owner decision.
- The future invoice/receipt issue command must call `snapshotForIssue()`
  inside its business transaction. That read locks the singleton until commit
  and returns an immutable value containing the current identity, blank or
  approved contacts, currency/time-zone, logo identity/version and settings
  version. Issued-document JSON/HTML/PDF rendering must use only its stored
  snapshot, never a join to current settings. The real issue commands and
  renderers are not yet built; a disposable fixture verifies the boundary.
- Production GET/PUT `/api/v1/admin/company` require the current
  `settings.manage` grant under owner decision 00.07. The version and
  future-document snapshot rules above still apply.

### I037 - Approved versioned logo intake (07.05)

- This is a technical safety default, **not** an approval of artwork.
  Production logo administration uses the same `settings.manage` grant as
  company settings under owner decision 00.07. An authenticated principal
  cannot activate a logo until its exact exported artwork is approved separately.
- Intake accepts only static PNG, at most 2,000,000 bytes, 32–4096 pixels
  per dimension and at most 16,000,000 pixels, with 8-bit RGB, indexed or
  RGBA encoding. The server validates PNG chunk types/order, CRC, decoded
  dimensions and trailing bytes; it does not serve user-supplied SVG, HTML,
  animation or executable content. Filenames are reduced to safe display
  names and never used as storage paths. A local host-protected manifest must
  contain the exact SHA-256 and variant; the browser cannot self-approve a
  file. Missing/invalid manifests fail closed. The three intake labels are
  FULL_COLOR, MONOCHROME and MONOGRAM; the actual variants must still be
  checked against LogoSpecs.pdf when supplied.
- Each accepted image is an immutable `brand_asset` row, with a variant-scoped
  increasing version and checksum. A versioned company-settings update points
  to the selected asset instead of overwriting older bytes. Same-file replay
  is idempotent; a stale conflicting selection returns 409. The existing
  database immutability and foreign-key guards retain referenced assets for
  invoices, receipts and their pending render jobs. The UI fetches only the
  active image through an authenticated same-origin PNG response. It uses the
  KB's 120 px screen minimum with provisional 24 px padding; exact clear-space
  geometry and print-size sign-off remain blocked without LogoSpecs.pdf and
  a real approved export. No production asset has been approved or installed.

### I038 - Company editor and catalog-slice staging (07.06)

- This is UI/test staging, **not** a resolution of 00.02 or approval of a
  production price, contact, address or logo. The company editor sends only
  editable fields with CSRF and a quoted settings version to the existing
  PUT API. It clearly states that edits affect future documents only. A
  changed address requires a separate visible acknowledgement in the form;
  the supplied `صاحية اللبن` spelling remains the current value.
- A 409 or uncertain response blocks blind resubmission. The operator must
  fetch the latest settings and explicitly review the in-memory draft before
  saving again. The active-logo preview/upload remains the separate 07.05
  versioned flow; no new route for arbitrary historical-logo selection is
  invented beyond Appendix C.
- A disposable PostgreSQL service fixture uses clearly labelled TEST-ONLY
  company/logo and `17.25` SAR catalog values to exercise manager-to-employee
  selection and retirement. Its test-only manager gate does not run in the
  production service. Browser checks against the real HTTPS production
  configuration verify that the unresolved catalog/settings gates return 403.
  A separate browser route fixture checks only the form transport and copy;
  it is not evidence of live administration. No fixture value is promoted to
  live configuration, and order-entry UI remains future work.
- The browser integration check exposed that a JSON decimal string could not
  bind to `BigDecimal` under the strict scalar-coercion policy. The catalog
  controller now binds a wire DTO with `grossPrice` as a string or null, then
  validates/parses it to server-side decimal money. JSON numeric prices remain
  malformed (400), while syntactically invalid decimal text is business
  validation (422). This repairs the existing 04.01 decimal-string contract;
  it does not alter catalog prices or authorize a blocked route.

### I039 - Pure pricing input and allocation representation (08.01)

- This is a technical representation of KB §7.2 and D05/D06, **not** a new
  business price or discount rule. A caller first resolves an active catalog
  item's UUID, verified catalog price and version. The calculator takes only
  the ordered UUID/price/quantity values, pricing mode and discount; it has no
  repository, transaction, HTTP or clock access. It derives 1-based line
  positions from the list order. In manual mode each line additionally needs
  a positive applied unit price and the discount must be zero; catalog mode
  rejects manual price fields.
- Price and quantity inputs with excess scale are rejected, including trailing
  precision that would happen to round to the same value. Accepted values are
  represented at two money and three quantity decimals without altering
  their numeric amount. Whole-order discount is rounded HALF_UP, then exact
  integer-cent proportional shares are floored and leftover cents assigned
  by largest remainder and original line position. This is mathematically
  equivalent to the KB's allocation rule without a division precision limit.
- The 100,000,000.00 SAR limit applies to the final post-discount gross total,
  matching the released `sales_order.gross_total` constraint. Pre-discount
  gross is still preserved and reconciled, and every line must remain
  positive after rounding/allocation. This does not authorize a catalog
  price, change the 15% MVP VAT, or substitute for the future order service's
  catalog/version validation and persistence transaction.
- The calculator raises a pricing-domain code and Arabic message, not a web
  response object. The future API boundary must map these validation failures
  to 422 consistently without importing HTTP concerns into the calculator.

### I040 - Price selection and draft mode-switch preview (08.02)

- This is an implementation choice for KB §7.2, not a new pricing requirement.
  New lines carry catalog UUID and expected version, but no client-supplied
  catalog price. A locked active catalog row supplies the price and snapshot;
  a changed version is a 409 conflict. In CATALOG mode any unit-price field is
  rejected as an override, even if it equals the current catalog price.
- Existing draft lines use their stored catalog-price/name/category/version
  snapshots even if the live catalog changed or the item was retired. An
  explicit refresh, guarded by draft creator/own-update/current-version and
  expected catalog version, produces a candidate snapshot for an atomic future
  order update; a preview alone does not rewrite the saved line.
- A normal MANUAL request must contain a positive inclusive unit price for
  every line and a zero preset discount. The explicit mode-switch helper
  clears the discount when entering MANUAL and drops unit-price fields when
  returning to CATALOG. Switching into MANUAL without prices is incomplete
  and rejected; no manual prices are fabricated from catalog values. Both
  paths recalculate with the server's pure decimal calculator.
- This resolver is transaction-bound backend preparation. Order command
  persistence, authenticated HTTP preview and the order-entry UI remain later
  instructions; no production price or order was set by 08.02.

### I041 - Pure cent-allocation and inclusive-tax components (08.03)

- `DiscountAllocator` and `TaxCalculator` are pure Java components extracted
  from the existing 08.01 calculator without changing the KB's arithmetic.
  The allocator accepts already-rounded positive two-decimal line grosses in
  list/position order and supported catalog discount rates. Integer-cent
  products retain exact fractional remainders with no intermediate decimal
  truncation; list order resolves ties. It returns immutable per-line amounts
  whose sum equals the HALF_UP whole-order discount.
- The tax component first HALF_UP rounds each unit-gross × quantity product,
  then derives net = HALF_UP(final inclusive gross / 1.15) and VAT as the
  residual. It rejects nonpositive final gross. The composed order calculator
  continues to reject zero-rounded lines and zero-value orders and sums the
  line values. It never calculates VAT from an independently rounded order
  gross. This is code organization, not a new rate, price or business rule.

### I042 - Preview-only request and confirmed UI state (08.05)

- The preview accepts pricing mode, discount, and 1–100 catalog selections with
  an expected catalog version and decimal-string quantity; manual price is
  present only in MANUAL mode. This separate DTO avoids inventing a saved
  order, customer or creator in a calculation request. Strict JSON unknown-
  property handling rejects submitted totals, creator IDs, order numbers and
  other unrecognized fields as malformed 400; valid-shape business violations
  use Arabic 422, while a changed catalog version uses 409.
- The authenticated, CSRF-protected POST response is no-store and includes
  server-calculated decimal strings and matched catalog versions. It joins a
  transaction only to lock/verify catalog rows and the maintenance state; it
  does not call a number allocator or persist order, document or payment data.
  Authentication/CSRF session bookkeeping is separate from business data.
- Until the later full order editor exists, `/orders/new` provides a clearly
  marked one-line preview-only form. It has no save/issue/payment control.
  The displayed summary is keyed to the exact current draft and shown only
  after a successful response; input changes abort older requests, and errors
  never masquerade as a saved order. The 115.00 active item used by browser
  verification is in the disposable test fixture only, not the live catalog.

### I043 - Transactional order-create command contract (09.01)

- This is an implementation detail, not a new project-owner requirement. Each
  create line supplies the catalog ID and expected catalog version already used
  by preview. The server re-locks and verifies that version during the create
  transaction; it never trusts a browser price in CATALOG mode. A saved line
  includes the verified catalog version, historical catalog/category/name/unit
  snapshots, applied price, quantity, note and exact calculated amounts.
- Optional buyer text and line notes are stripped at their boundaries; empty
  text becomes absent. The optional mobile is converted from Arabic/Persian
  digits to the validated ten-digit ASCII form. The command hash is built from
  these normalized values and ordered lines, so a response-loss retry of the
  same intended input replays the committed 201 body and Location. Reusing a
  key with different normalized content remains 409.
- The service uses the existing transaction-bound idempotency claim. It
  calculates and verifies before allocating a sequence value, then inserts the
  pending order, its ordered lines and a minimal ORDER_CREATED event in that
  transaction. It returns the committed response only after the transaction
  completes. No task, payment method, fulfillment state, invoice or payment is
  created by this command. The Location is reserved for the later detail route;
  the complete saved representation is in the 201 body now.

### I044 - Scoped order-read filter and projection contract (09.02)

- This is an implementation detail, not a change to the KB's own/all grants.
  `GET /orders` and `GET /orders/{id}` require the applicable read grant and
  put the creator predicate in SQL for own-scope users. A missing UUID and an
  existing but inaccessible UUID return the same Arabic 404 code/message;
  technician-only users receive 403 before any order rows are loaded.
- The list accepts `search` across padded order number, saved customer name
  and normalized mobile, plus exact status, mobile, creator UUID, catalog-item
  UUID, issue state, and UTC creation interval filters. `createdFrom` is
  inclusive and `createdTo` exclusive, matching the KB period convention.
  `issueState` is `ISSUED`/`UNISSUED` based on invoice linkage and is never
  treated as another financial status. Item matching uses `EXISTS`, so two
  matching lines count as one whole order. A fixed sort enum and bound values
  prevent arbitrary SQL; repeated or unknown query keys are 400.
- The list count and page are read within one repeatable-read transaction.
  Detail returns immutable saved line/category/price/tax snapshots, historical
  optional catalog version, order creator/time/version, and separate invoice,
  payment and refund actor/timestamp metadata where present. It does not
  resolve old commercial fields from the current catalog. Action hints remain
  advisory and do not authorize mutations. Report routes stay blocked under
  unresolved owner decision 00.02.

### I045 - Eligible order update payload and saved-line identity (09.03)

- This is an implementation detail, not an amendment to ownership or lifecycle
  rules. `PUT /orders/{id}` requires a quoted current `If-Match` version. The
  dedicated request record has buyer fields, mode, discount and ordered lines;
  status, creator, number, invoice identity and client totals are not accepted.
- A saved line is identified by its stable UUID from order detail. Retaining
  that ID carries its catalog/category/name/unit/reference-price snapshot
  forward, even if the live catalog changes. A new line requires the current
  catalog version; a saved line needs the current version only when explicitly
  refreshing its catalog snapshot. Omitted saved lines are removed from an
  eligible draft. The submitted line order becomes the new position order.
- Every eligible update recalculates all line and order monetary values on the
  server. The order row lock, version predicate, pending/unissued check,
  replacement of lines and single `ORDER_UPDATED` event share one transaction.
  Replaying an already committed PUT with the old version gets 409 rather than
  applying another change. No edit-all privilege is implied by manager read.

### I046 - Permanent draft-order deletion response and event (09.04)

- This is an implementation detail under KB D03, not a new deletion right.
  `DELETE /orders/{id}` requires the quoted current `If-Match` version and
  returns 204 only after the guarded delete and its event commit. It does not
  allocate or reset any business-number sequence value. A repeated DELETE
  after success sees a missing resource (404); a stale version while the
  order still exists is 409. No `Idempotency-Key` is added to this versioned
  DELETE route.
- A prior create command's idempotency record remains immutable after its
  draft is deleted. Replaying the same create key returns the recorded original
  response but cannot recreate the removed row; subsequent detail lookup is
  404. A client with an uncertain DELETE response must read/refresh before
  further action, not blindly send another DELETE.
- The transaction records one `ORDER_DELETED` event with the historical owner
  and deletion version. Because its aggregate no longer exists, recipient
  rechecking uses that immutable event owner plus the user's current active
  account and order-read grant, and never grants access to any deleted
  commercial payload. The UI shows a destructive Arabic confirmation with
  number and irreversibility warning only when the backend action hint permits
  deletion; the service enforces the rule independently.

### I047 - Saved-draft preview and editor command handling (09.05)

- This is an implementation detail, not a change to order ownership or catalog
  history rules. Side-effect-free `POST /orders/preview` accepts an optional
  order ID and current version together for eligible draft edits. Saved line
  IDs use persisted catalog snapshots; new lines require the current active
  catalog version. The update policy checks creator, `orders.update.own`,
  pending/unissued state and version before showing an edit preview. A create
  preview still requires `orders.create` and cannot accept saved line IDs.
- The editor keeps optional buyer text and notes in memory through validation
  failures. It shows money only from a preview response matching the exact
  current inputs. Mode switches clear incompatible discount and manual-price
  fields. Create retains one idempotency key after an uncertain response and
  reconciles explicitly; versioned edits are not blindly retried.
- `/orders/preview` remains a separate calculation-only diagnostic page for
  prior checks; `/orders/new` is the connected create screen. Test prices are
  not production defaults.

### I048 - Order list date filters and staged financial action slots (09.06)

- This is a UI/query implementation detail, not a new business rule. The
  order-list date controls represent complete Riyadh Gregorian calendar days:
  the start becomes an inclusive UTC instant and the next day becomes an
  exclusive UTC instant for `createdAt` filtering. The URL retains selected
  filter values; the backend remains the sole own/all read-scope authority.
- List summaries contain no per-order action policy hints, so edit/delete
  controls appear only on a detail response and only for a pending, unissued
  order with the corresponding backend `availableActions` permission. Manager
  all-read access alone supplies no commercial edit right.
- Issue/print invoice, confirm payment/refund and print receipt are distinct
  visible disabled slots until the corresponding real service, lifecycle and
  authorization checks are implemented. An issued but unpaid order is shown
  as permanently commercial-data-locked under the KB MVP rule. A UI hint or
  disabled control never substitutes for server authorization.

### I049 - Self-contained historical document snapshot format (10.01)

- This is an implementation format choice, not a change to the KB's document
  contents or authorization. An invoice/receipt stores structured issue-time
  JSON plus exact escaped, complete Arabic HTML under a retained invoice
  template version (`invoice-v1` or, for new issuance after 10.03, `invoice-v2`)
  or `receipt-v1`. The HTML embeds the retained Almarai-v1 regular/bold font bytes,
  inline print CSS and the approved issue-time PNG logo as data URLs. It has a
  restrictive CSP and no external URL/font/script dependency. This costs
  additional database space per document but preserves reproduction after a
  release upgrade or renderer restart without relying on current templates.
- The structured payload records company/settings version, buyer, creator and
  issuer/cashier display names, order and document numbers, UTC issue time,
  complete saved line/amount snapshots, font checksums, template version and
  logo identity/version/checksum. The receipt captures only the invoice link
  existing at payment time. Invoice payload/HTML omit mutable current payment
  status. The existing immutable brand-asset rows and document foreign keys
  are retained as a second provenance path; no old logo row is replaced.
- An internal insert-only snapshot store requires a pre-existing business
  transaction and checks snapshot/document identity. It does not issue or pay
  an order, allocate a number, authorize a caller, expose routes or render a
  PDF. Those steps remain the responsibility of later protected services.
  Render state, attempts, checksum and PDF cache stay outside the factory
  payload and remain governed by the existing database cache-only guards.

### I050 - Existing-invoice command response and issue-time precision (10.02)

- This is an implementation contract, not an owner-confirmed change to invoice
  eligibility. `POST /orders/{id}/invoice` requires an Idempotency-Key and
  checks the current actor's own/all issue grant against the actual order on
  every attempt. First issuance returns 201 with the invoice identity; a new
  key on an already issued authorized order returns the existing invoice with
  200 and no new number/job/event. An exact successful key replay returns its
  original stored result. Reusing a key for another target remains 409.
- Issuance serializes on the order row and permits only pending or paid orders;
  refunded orders are rejected. The one transaction stores the immutable
  snapshot, invoice link and version, durable render job, event and command
  result. PDF rendering is outside that transaction and cannot undo issuance.
  The order's three-state financial status does not change. The issue instant
  is rounded down to PostgreSQL's microsecond precision before snapshot/SQL
  persistence so both representations agree exactly.

### I051 - Invoice A4 template revision and low-ink approval boundary (10.03)

- This is a template implementation choice, not a source-rule amendment or
  approval of new brand artwork. New invoices use `invoice-v2`; persisted
  `invoice-v1` HTML and receipt-v1 output remain unchanged. Invoice-v2 stores
  its complete A4 RTL HTML with embedded approved issue-time logo and retained
  local font bytes. Repeated table headers identify the invoice/order/company
  on each page; CSS paged-media counters print page/total numbering. The
  taxable-base label means the saved net amount, not a newly computed amount.
- The low-ink stylesheet is retained as preparation only. It is not enabled
  and no color-logo grayscale conversion is treated as an approved brand
  variant. The owner must supply/approve the LogoSpecs.pdf artwork and a
  monochrome PNG variant before low-ink invoices can be offered. Test-only
  synthetic artwork used in PDF QA has no production approval or catalog role.
- The exact KB legal-boundary footer is retained. This internal invoice makes
  no external e-invoicing, QR, clearance or cryptographic compliance claim.

### I052 - One-shot local PDF process and queue bounds (10.04)

- This is a technical implementation choice, not a new business rule. The app
  owns one PDF executor thread with one waiting slot. Each render launches a
  one-shot local Java/Playwright 1.63.0 child, uses matching bundled Chromium,
  and returns bytes/SHA-256 against the supplied existing document ID. The
  child has no listener, database credential, commercial calculation or write
  access to order state. The process boundary permits a hard time limit and
  descendant-process cleanup if Chromium stalls.
- Each child is limited to a 128 MiB Java heap and a 90-second render budget;
  its Chromium/Node/native memory is additional to the app's 512 MiB heap and
  must be measured against the proposed 1,792 MiB app-container ceiling.
  A second queued request may wait for the first within a bounded overall
  budget; a third is rejected as busy. These are starting limits to test, not
  a claim of measured host resource use.
- Only retained invoice-v1/v2 or receipt-v1/v2 snapshots pass the internal intake
  policy. Escaped HTML, restrictive CSP, JavaScript-disabled browser context,
  offline mode and request interception all fail closed on nonlocal resources.
  The browser is installed into the Linux image during connected build, not
  downloaded at production startup. The exact build image is not yet verified
  because the selected Windows host lacks Docker/WSL; 10.04 stays partial
  until Linux/amd64 image and WAN-disconnected tests run.

### I053 - Durable document-render retry cycle (10.05)

- This is an implementation limit, not a new issuance or financial rule. A
  `document_job` is the one durable render identity for its existing invoice
  or receipt. A worker claims one due job using PostgreSQL row locking and a
  unique claim token. The claim lease is 180 seconds, longer than the local
  renderer's 90-second deadline; an expired claim can be recovered without
  inserting another document. A stale token cannot persist a PDF or failure.
- A retry cycle permits five automatic attempts. Failure backoff is 5, 30,
  120 and 600 seconds after attempts one through four. An interrupted fifth
  claim becomes terminal FAILED when recovered. An authorized explicit retry
  resets only the existing job's cycle count; the document's render-attempt
  count and immutable business snapshot are retained. It never reruns issue
  or payment, changes an order state, or allocates another document number.
- PDF bytes must satisfy the existing PostgreSQL 10 MB cache constraint and
  checksum check. Successful cache write and job acknowledgement share one
  transaction. The failed snapshot remains authoritative and the order stays
  locked. Status/retry reads use `documents.print.own/all` and the original
  order creator, with no hidden manager takeover or broader report grant.

### I054 - Authenticated cached-PDF read contract (10.06)

- This is an implementation response choice, not permission to create a
  document by printing. `GET /invoices/{id}/pdf` and
  `GET /receipts/{id}/pdf` return the existing cached bytes as inline
  `application/pdf` with `Cache-Control: no-store`. A missing or foreign-owned
  ID returns the same 404; absence of any document-print grant returns 403.
  Existing PENDING and FAILED documents return Arabic 409 errors with distinct
  `DOCUMENT_PDF_PENDING` and `DOCUMENT_PDF_FAILED` codes, never an empty or
  newly issued PDF. Every request re-evaluates the current authenticated
  session and own/all grant against the linked order creator.
- The browser print control opens the authenticated PDF URL in a new tab for
  the browser's normal PDF print action. It appears only when the retained
  document render is READY. Before invoice issuance or receipt creation, the
  corresponding control is disabled with an Arabic explanation. The app does
  not infer a successful physical print from opening, copying, cancelling or
  failing the workstation print dialog, and records no financial event for it.
  Existing payment detail exposes a nullable receipt ID/number only to allow
  navigation to an already-created receipt; it does not create one.

### I055 - Receipt-v2 retained layout and historical-render test boundary (10.08)

- This records an implementation version, not an early payment command. New
  receipt snapshots use `receipt-v2`: A4 portrait, embedded Almarai fonts,
  approved issue-time logo bytes, 35 mm minimum displayed logo width, isolated
  LTR identifiers, page numbering, the full recorded net/VAT/gross amounts,
  order identity, optional buyer fields, cashier and confirmation time. The
  exact standalone acknowledgement is **تم تسجيل تأكيد السداد في النظام.**
- The snapshot stores the payment amounts explicitly and includes an invoice
  ID/number only when both existed at confirmation time. A later invoice does
  not alter a receipt created without that reference. Existing receipt-v1
  snapshots stay accepted and unchanged; render workers use stored HTML, not
  the current template or current company/catalog/user/logo values.
- Receipt/payment creation remains intentionally unwired until Section 11.
  Tests may create marked disposable payment/receipt fixtures only to prove
  template, persistence, retry and authorization behavior.

### I056 - Separate current financial position from dated event activity (11.05)

- This is an internal read-model implementation of KB §13.2, not a new financial
  action or report-access decision. Current position sums saved order gross by
  `PENDING_PAYMENT`, `PAID` and `REFUNDED` status separately; non-refunded order
  value is pending plus currently paid. Recorded refund events are displayed as
  a separate all-time measure and are never subtracted from currently paid.
- Period activity reads immutable `order_payment.paid_at` and
  `order_refund.refunded_at` in the same half-open UTC interval. Riyadh calendar
  date inputs become local-midnight UTC bounds, with the inclusive last UI day
  converted to the following midnight. Net collections are payment gross less
  refund gross and may be negative. Pending value and non-refunded order value
  are not cash collected, profit or ledger balances.
- Each current-position or period read uses one repeatable-read transaction.
  The query foundation has no HTTP route; report authorization remains blocked
  under 00.02 and is not inferred from this implementation.

### I057 - Task upload policy and multipart envelope (12.01)

- This implements KB §11's starter extension list and executable/script
  exclusions as a bundled baseline with an optional absolute-path protected
  local properties override. The ten KB script/executable extensions stay
  denied even if an override attempts to allow them. ZIP is disabled by
  default and may only be enabled as opaque storage; no extraction is added.
- Exactly 20,000,000 file bytes and ten task attachments are fixed policy
  constants. Multipart request allowance is 101,000,000 bytes, leaving a
  separate 1,000,000-byte envelope for fields/headers; it does not raise the
  file limit. Spring writes multipart files to disk from byte zero, and the
  development Nginx upload location uses the same request ceiling with proxy
  buffering off. A servlet admission filter holds at most two concurrent
  upload request slots in the single app process.
- Known executable headers and obvious active script/HTML content are rejected
  when the upload handler invokes the policy. This bounded-prefix check is not
  a substitute for complete format validation. The task attach command and
  full proxy transport-chain test remain later work. Agency Adobe samples
  are still required. The Docker engine is available but no Linux image is
  cached, and no Nginx transport test has run. No format outside the KB
  starter list is claimed verified for agency use.

### I058 - Owner-scoped upload staging (12.02)

- This is an implementation detail, **not** a newly confirmed business rule.
  Migration V16 adds `STAGED` to distinguish an uploaded, not-yet-verified disk
  file from `VERIFIED` final file-object metadata. The 24-hour expiry is
  recorded at upload creation; later cleanup/finalization work must honor it.
- An authenticated account with `tasks.create` may post one multipart `file`
  with CSRF. The response exposes only an opaque temporary upload UUID, state,
  measured byte count and expiry. The separate random storage key and token
  stay server-side; no client filename becomes a storage path. A caller may
  delete only its own unconsumed `STAGED` or `FAILED` upload. A bound or
  currently in-flight upload cannot be deleted through that endpoint.
- The global two-slot filter spans multipart parsing and streaming on the
  single app process. A full client upload-progress UI is future task-form
  work; the endpoint returns a clear Arabic 429 busy response. Disk write
  failures leave an internal `FAILED` record for bounded later cleanup.

### I059 - Validated design-file intake (12.03)

- This is an implementation detail, **not** a newly confirmed business rule.
  A submitted filename is normalized for display, checked for traversal,
  control characters, reserved names and length, and never used as a disk path.
  A separate random storage key names the staged file. A download response must
  use an attachment disposition with the safe UTF-8 name; rendered names must
  be escaped by the UI.
- Intake measures and hashes the stream while enforcing the exact byte limit.
  Recognizable formats require a safe signature or parseable structure;
  passive SVG/XML and archives receive bounded structural checks. Native Adobe
  project formats without a reliable public signature remain explicitly opaque
  and are stored only, without server-side editing or preview. Client MIME is
  not trusted. Rejected files are removed and cannot become `STAGED`.
- The local tests use synthetic safe and malicious fixtures. Agency-approved
  design samples are still missing from `test-fixtures/adobe-samples/`, so
  format acceptance for actual agency work is not yet verified.

### I060 - Final file key and crash-retry boundary (12.04)

- This is an implementation detail, **not** a new confirmed business rule.
  Each staged row reserves a distinct random final key before disk movement.
  V18 adds that key without changing V17's validated name, MIME class and
  SHA-256. The service accepts only the uploader's unexpired `STAGED` row.
- Finalization re-reads actual bytes, checks their size and SHA-256 against
  the validated staged metadata, forces the staged file, then requires an
  atomic same-filesystem move into a UUID-named final directory. It does not
  silently fall back to copying when the mount cannot perform an atomic move.
  The final file is rehashed before an immutable `file_object` and the
  `VERIFIED` temporary reference commit in one database transaction.
- A crash or database failure after the move can leave an orphan but no
  committed reference; the retained final key lets a retry revalidate that
  exact orphan and complete the reference. The implementation does not claim
  hardware power-loss immunity or a verified Windows/Docker bind-mount flush
  contract; those require the actual host recovery drill.

### I061 - Attachment replacement and upload consumption (12.05)

- This is an implementation detail, **not** a new confirmed business rule.
  The task command accepts a desired attachment list. A retained file ID must
  already be attached to that same task; every newly selected temporary ID
  must belong to the authenticated creator and remain unexpired and VERIFIED.
  The final blob is rechecked against immutable size/type/SHA-256 metadata
  during binding. The service rejects duplicate positions, files and upload
  IDs before writes.
- The task-save command invokes the existing internal finalizer for new STAGED
  selections. For an update, that finishes before the task row is locked and
  rechecked; a claim that wins while upload completes prevents mutation and
  leaves a verified, unconsumed upload for expiry. Create finalization occurs
  inside its idempotent command callback, so an exact response-loss replay
  returns the original task without trying to finalize a CONSUMED upload.
- On an eligible Created-task edit, the backend holds the parent row lock,
  replaces the attachment rows in one transaction, preserves `attached_at`
  for retained files and marks newly bound temporary uploads CONSUMED. This
  permits position swaps without relaxing the database's immutable-after-start
  trigger. A failed save rolls back consumption and leaves finalized staging
  data to expire safely. No file blob is overwritten or automatically deleted
  when an attachment is removed from a draft.
- Public task routes and the user interface are not released by this internal
  command slice. Their later authorization/idempotency/browser checks remain
  separate release conditions.

### I062 - Passive task-file retrieval and preview budget (12.06)

- This is an implementation detail, **not** a new confirmed business rule.
  A file URL contains only its opaque file UUID. Every download or thumbnail
  request resolves that UUID through an attached production task and current
  own/all task-read authorization. Inaccessible and unbound IDs share the
  ordinary not-found response; no storage key or direct file path is exposed.
- Original files are always returned as octet-stream attachments with a
  sanitized UTF-8 filename, `nosniff`, no-store and same-origin resource
  policy. PDF and native design files remain download-only. Browser inline
  content is a newly encoded PNG thumbnail, never original SVG/HTML/PDF bytes.
- Only validated PNG/JPEG metadata is eligible for thumbnail decoding. The
  server checks source dimensions against the KB's 20,000,000-pixel limit
  before decode, subsamples to a maximum 512-pixel edge, caps PNG output at
  2 MB, admits one decoder job with no queue and times out requests after
  five seconds. Timeout may leave a non-interruptible decoder occupied, in
  which case later requests fail busy instead of admitting unbounded work.
- The read-only task detail API returns authorized attachment metadata for
  the UI. It does not release task mutations, public storage access or active
  native-file preview. Browser/host-mount verification remains a separate
  release condition.

### I063 - Task upload UI and draft-save boundary (12.07)

- This is an implementation detail, **not** a new confirmed business rule.
  The existing `POST /uploads` contract returns a `STAGED` temporary ID, not
  a fully verified or task-bound file. The browser keeps that ID only in
  memory for the current draft. The task-save service performs finalization
  and consumes the reference transactionally; only the saved task detail may
  label it a production attachment and expose its protected download URL.
- The browser sends one file per request, shows XHR byte-transfer progress,
  enforces the KB 20,000,000-byte and ten-attachment limits before dispatch,
  and offers category choice, cancellation and retry. Reaching 100% upload
  bytes does not assert server validation or task-save success. An aborted
  response can leave an expiring server-side staged object; it is not
  presented as a saved task attachment.
- Task creation uses the established Idempotency-Key transaction with an
  explicit same-key reconciliation action for uncertain responses. Draft
  edits use If-Match and show conflict/uncertain outcomes without silently
  replaying a changed request. The UI disables edits after the task is no
  longer Created or the current actor is not its eligible creator; the
  service repeats that guard after upload finalization under the task lock.
- This instruction releases only task draft POST/PUT, read-only detail and
  file retrieval in the UI. The task queue, technician transitions and
  option-selection editor remain distinct later work. Existing option codes
  are preserved unchanged when editing a task through this screen.

### I064 - File cleanup boundary (12.08)

- This is an implementation detail, **not** a new confirmed business rule.
  Abandoned temporary uploads become eligible at their persisted 24-hour
  expiry. A bounded hourly worker records staging/final UUID keys in a durable
  database queue; file removal is eventual, not part of a successful task
  response. Eligible task deletion and Created-task attachment replacement
  enqueue only their affected final keys in the business transaction.
- Before physical removal, cleanup locks the temporary owner and file-object
  rows and checks retained task attachments. An in-progress staging stream is
  held by a local work ticket and skipped; an in-progress finalizer owns its
  temporary row lock. A retained attachment is never deleted to manage disk
  capacity, even when an obsolete cleanup job exists.
- Only application-generated UUID keys under the configured staging/final
  roots can be removed. The worker refuses symlinks and unexpected directory
  contents. A filesystem failure leaves/retries the durable job. The normal
  maintenance lease pauses expiry and physical cleanup until explicit release.
  Actual Docker/Windows mount and power-loss behavior require host verification.

### I065 - Provisional capacity admission and warning contract (12.09)

- This is an implementation detail, **not** a confirmed business storage
  requirement. Start from the measured 01.06 plan's 50,000,000,000-byte
  untouched host reserve and 20 GiB backup-staging forecast. Before accepting
  a new multipart upload, require 82,000,000 extra bytes for two possible
  21 MB multipart spool files plus two 20 MB staging files. Production's
  multipart temporary directory must be pre-created on the upload mount and
  the application refuses a different filesystem. These are conservative provisional
  thresholds, to be remeasured on the actual Docker/Windows installation.
- Measure usable/total bytes on the configured upload volume and logical
  staged/final file bytes from PostgreSQL. Also query current database size
  against a provisional 10 GiB budget plus a 1 MiB per-upload database growth
  allowance. That budget is **not** a measurement of the PostgreSQL volume's
  physical free space; production approval requires host/WSL/Docker validation.
- At 80% and 90% host-volume or database-budget usage, expose Arabic warning
  levels to users with `tasks.create` through the narrow upload-capacity route.
  When the reserve check blocks intake, retain the 80%/90% text in the blocked
  message where applicable. An unreadable volume or unavailable database fails
  upload admission closed with an Arabic 503; existing reads are not disabled.
- The filter checks before multipart parsing and the upload service rechecks
  before staging. This is an admission guard, not a promise against a sudden
  concurrent OS-level disk failure; streamed I/O failures leave only failed
  temporary metadata for later expiry. No referenced business file is removed
  to recover space. Operator-configurable thresholds must be reviewed against
  real agency files and backup growth before live use.

### I066 - Selectable task options and retained labels (13.01)

- The seven Appendix A task-option codes and Arabic labels are seeded unchanged. The authenticated `GET /api/v1/tasks/options` endpoint returns current active definitions to users with `tasks.create` or `tasks.update.own`; this is a presentation/read choice, not a new permission.
- A task stores each selected code with its creation-time Arabic label. Editing a still-Created task retains the original label for any unchanged selection, even if the current definition is renamed or retired. Removing an option deletes only that selection; newly added options must still be active and snapshot their then-current label. This implements the KB's history-preservation rule without rewriting past task text.
- The screen offers optional multi-selection and displays saved labels for retained choices. A retired saved choice may be removed but cannot be newly selected. The independent task display number remains the pre-recorded `T-` plus eight digits; no order relationship is inferred.

### I067 - Task-list filter and current-action projection (13.02)

- The task list uses the established zero-based 25/default, 100/maximum page contract. It accepts status, creator ID, technician ID, UTC `createdFrom` inclusive and `createdTo` exclusive, safe title/display-number search, and a comma-separated `optionCodes` filter (up to 20 distinct stable codes, matching any selected code). The personal `myInProgress=true` filter means `IN_PROGRESS` and assignee equals the authenticated actor; it never broadens own/all read scope. These are implementation choices for the KB's otherwise unspecified task-list parameter syntax, not new source requirements.
- The default sort is newest creation first with task UUID as a deterministic tie-breaker. Option matching uses `EXISTS`, so a task carrying multiple matching options appears and counts once. Unknown/duplicate/malformed filters are rejected under the existing Arabic validation contract.
- Task details expose the saved specification, option code/label snapshots, protected file references, creator/technician display names, lifecycle timestamps/reason, version, and current allowed-action hints. At 13.02, hints covered only released UPDATE/DELETE actions; START was added at 13.04 and COMPLETE/FAIL at 13.05 as their backend routes were released. No order or financial projection is added.

### I068 - Eligible draft-task mutation and cleanup boundary (13.03)

- The pre-existing `TaskDraftService` is the task update/delete command service for this MVP; no parallel generic `TaskService` or edit-anything route is introduced. It checks the authenticated actor's corresponding own-task grant and locks the task row before enforcing creator identity, `CREATED` state and `If-Match` version in the transaction.
- New uploads may be finalized before acquiring the task lock, as required by the earlier upload/claim-race workflow. A claim or authorization failure then leaves only an unconsumed, expiring verified upload; it never changes the saved task or its attachments. The task lock and guards are repeated after finalization. All specification, option, attachment, event and version writes share one database transaction, so a late attachment error rolls them back together.
- Eligible deletion removes the task and child references immediately and permanently; physical unreferenced blobs are queued for later guarded cleanup, not erased as part of the response. The independent task sequence is never decremented or reused. Manager membership and role union do not bypass creator/state/version checks; a multi-role actor with an own-task grant can act only on their own eligible draft.

### I069 - Atomic task-start command contract (13.04)

- `POST /api/v1/tasks/{id}/start` takes no body or browser-supplied assignee. An authenticated actor with `tasks.start` supplies the technician identity through the current server session; a nonempty body is a 400 request error. The existing conditional PostgreSQL update is the claim linearization point: it changes only an unassigned `CREATED` row, sets the assignee and server timestamp together, and increments the version. There is no per-technician capacity limit.
- A caller supplies an `Idempotency-Key`. The claim, `TASK_STARTED` owner-scoped event and replayable result commit in the same transaction. The same authorized actor replaying the same key receives the saved start result without a second claim or event; a different actor/key cannot take over an already-started task. A lost claim race returns 409 `TASK_ALREADY_STARTED` with the required Arabic sentence; clients should refresh task detail for the current assignment. This is an implementation contract for the source-required atomicity, not an added business permission.

### I070 - Terminal task commands and clock regression (13.05)

- `complete` and `fail` are distinct Idempotency-Key commands. They lock the task row, require the matching execution grant, `IN_PROGRESS` and the exact assigned account, then commit one terminal state/version, end timestamp, scoped event and replay result together. The commands do not require an additional `If-Match` header: the row lock and state/assignee predicate serialize competing outcomes; an exact same-key retry returns the prior result after grant reauthorization. No reassignment, reopen, reverse transition, manager takeover or new proof-upload operation is added.
- Completion takes no body and stores no failure reason. Failure accepts only a `failureReason` string, trims surrounding whitespace and requires 1–2,000 Unicode code points with at least one letter or digit; control and bidi-override characters are rejected. This is an implementation interpretation of meaningful text, not an invented source example. An invalid reason is 422; malformed/extra request fields are 400. The normalized reason is used for both the idempotency request hash and persisted task data.
- The end instant comes from PostgreSQL `clock_timestamp()` after acquiring the row lock. If it precedes the retained start instant, the command returns Arabic 503 `TASK_CLOCK_BACKWARDS`, keeps the task InProgress, and records a `TASK_END_BEFORE_START` anomaly in the local clock monitor/operations summary. No old timestamp is rewritten or silently clamped.

### I071 - Connected task queue and execution UI (13.06)

- The task queue opens on all states, represented by an omitted status query parameter. A collapsed filter card contains search and five status choices; `myInProgress` appears on InProgress for accounts with `tasks.start`. Search/page/size/status live in the URL and are sent only to the scoped backend list. This filter presentation is not a new task visibility rule. The backend remains the authority for own/all scope and assignment.
- Task detail renders saved Arabic specification, assignee/times, snapshotted option labels and protected attachment endpoints. START/COMPLETE/FAIL controls are shown only when the detail API marks the corresponding action permitted. The client still sends an idempotency key and treats an uncertain response as unresolved; a visible same-key reconciliation is offered. The server independently rechecks grant, assignee and lifecycle on every attempt.
- Completion/failure use the existing focus-managed Arabic confirmation dialog, with a required failure reason and explicit finality text. The screen offers no order selector, payment prerequisite, task reassignment or post-start proof-upload affordance. UI display checks cannot substitute for the backend permission tests.

### I072 - Task claim timestamp after a competing edit (13.07)

- A real edit/start race showed that PostgreSQL `CURRENT_TIMESTAMP` reflects the transaction start, which can precede a competing edit that commits while the claim waits for its row lock. The task metadata guard correctly rejects such a backwards `updated_at`, but the valid claim should not fail solely because it waited. The atomic guarded claim now takes `clock_timestamp()` for `started_at` and `updated_at` in its update statement after lock acquisition. This preserves the source monotonic-time rule without clamping an existing timestamp or adding an override. The regression race test requires a valid claim and no post-claim content/attachment rewrite.
- The task acceptance suites use separate disposable schemas and local file roots; they do not establish the still-pending Windows/Docker mount, agency-file, LAN, backup or notification transport gates. No new role or task lifecycle permission is inferred from a successful browser control.

### I073 - Authenticated SSE transport and recipient recheck (14.01)

- `/api/v1/events` uses the existing server-side session over same-origin HTTPS. A fresh connection starts after the current committed event high-water mark; a reconnect may send a non-negative `Last-Event-ID` and replay later committed events. An invalid or future cursor is an Arabic 400. A ready frame has no event ID. Each change frame contains only event ID, type, opaque entity UUID and version; the stored JSON payload and financial amounts are never selected for delivery. This is a transport implementation choice, not an additional business permission.
- Each attempted send and replay rechecks the current session, absolute/human-idle deadlines, account authorization version, recipient scope, live role grants and current parent-entity read scope. The stream is closed after logout, expiry, reset, account disablement or grant change. SSE checks/heartbeats do not record human activity. A bounded 64-stream local transport polls the durable event table and emits a comment heartbeat after approximately 20 seconds without a change. Development Nginx disables buffering for this route; production proxy behavior remains a deployment check.
- A newly created task records an additional technician-role recipient event in the same task transaction, so current technicians with `tasks.read.all` can receive a minimal new-task signal while the creator retains their owner event. This does not grant technicians order or financial access. `TASK_STARTED` and deleted-task notifications are evaluated as task events; invoice-issued events resolve the invoice to its original order for read-scope checks. Unknown event types fail closed. Section 14.02 will decide client invalidation, sound and reconnect behavior; this section does not claim browser sounds or a finished notification UX.

### I074 - Seven-day SSE replay and retention boundary (14.02)

- `Last-Event-ID` remains the browser-native replay cursor; the same non-negative event ID may be supplied as `after` for a newly constructed EventSource after reload or a managed reconnect. The header takes precedence when both are present. An invalid or future cursor is Arabic 400. These are delivery positions, not authentication tokens or a business audit trail.
- Cleanup removes only `domain_event` rows older than seven days, in bounded transactions. Its V20 singleton watermark advances atomically with deletion and conservatively reports a replay gap if a cursor precedes any removed event. The server then sends `replay-gap` with `RETENTION_EXPIRED` and a new high-water position, skips the incomplete historical replay, and continues live delivery. This prevents an empty queue from masquerading as complete history. The client refetches authorized views before storing that resume position; it does not reconstruct state from event payloads.
- Each authenticated tab has one managed EventSource. Its last-seen ID is held in per-tab `sessionStorage`, scoped to the account and cleared on logout/revocation; it is not an auth credential. Errors close the source and reconnect after bounded 1–15 second backoff, checking `/auth/me` as a background request. A ready/reconnected stream refetches authorized queries even without a gap, covering interrupted transport and late commits. Neither SSE heartbeats nor that background check renew human inactivity. The worker uses the same maintenance admission/drain barrier as other cleanup and does not delete during a consistent backup.

### I075 - Permission-scoped live query refresh (14.03)

- An owner-tagged order/task event is now deliverable to the recorded creator with the corresponding own-read grant **or** to an active account with the current `orders.read.all`/`tasks.read.all` grant. User- and role-targeted scopes remain targeted. Deleted-aggregate notices use only the immutable event owner for own-read and the current all-read grant for other recipients; no deleted commercial data is sent. This is delivery routing for already-readable records, not a new business permission or an edit-all rule. The existing separate technician-role task-create event remains for historical compatibility, so a tab may see two minimal hints for the same new task.
- The React event provider treats a notice only as a reason to invalidate known cached API reads. Order changes refresh the current account's order lists and matching detail; `INVOICE_ISSUED` names an invoice rather than an order, so it refreshes permitted order details without deriving an order ID from the event. Financial changes also refresh existing document-render status only with a current document-print grant. Task changes refresh the current account's task lists and matching detail. The dashboard is refreshed for an order or task event only when the current account may read that domain. Own-only detail caches are eligible only when their saved creator is the current account. Unknown query keys are not fetched.
- Reconnect/retention gaps refetch only known queries permitted by current session grants. Login/logout/revocation clear cached sensitive state and event position. If another tab rotates the same-origin session to a different account, `/auth/me` detects the identity change, clears the old cache, command intents and event position, and rebinds the single event connection. Server APIs still enforce every read; client grants/event payloads are presentation and refresh hints only.

### I076 - Browser-activated local sound routing (14.04)

- Audio remains off until the current tab's user presses **تفعيل التنبيهات الصوتية** and playback succeeds from a local asset. The separate test-sound action and blocked-playback message are Arabic. Activation, the optional financial toggle and deduplication state remain in tab memory and are cleared on logout, revocation or identity switch; no browser auth token or sound preference is persisted. Closed, suspended or muted browsers are outside the sound guarantee.
- A user with current `tasks.start` and `tasks.read.all` hears one live `TASK_CREATED` sound after activation, including when both owner and technician-role outbox hints arrive. A terminal task sound is played only after a scoped task detail read confirms the current user is the creator. Other authorized task viewers receive silent refreshes. An authorized cashier/manager may opt in to payment/refund sounds, but only while that same order's detail route is open; this avoids sounding every financial event on every PC. These are implementation routing choices, not new business grants.
- The SSE `ready.highWater` value identifies events committed before a connection. Replayed notices update permitted queries but never play individual sounds; a replay backlog or retention gap yields one visible Arabic summary per connection. Event IDs and type/entity keys suppress duplicate delivery within a current session.
- The three expected local files are `task-new.wav`, `task-completed.wav` and `task-failed.wav`. None was supplied or approved in the project, so the playback control currently reports an Arabic failure on a real browser. Unit tests and the disposable HTTPS browser test use test-only playback spies; they do **not** constitute approval or audible AT41/NFR05 evidence. Release of 14.04 waits for approved files and a real target-browser/PC sound check.

## Decision amendment register

The project owner resolved report authorization and operations-status authorization on 23 September 2026, made customer details mandatory for orders and authorized catalog item creation from the frontend on 24 September 2026, and changed task linkage and company settings access on 26 September 2026. The amendments below govern those differences from the frozen knowledge base.

| Decision ID | Date | Affected rule | Classification | Project-owner direction | Implementation/test impact |
| --- | --- | --- | --- | --- | --- |
| 00.02 | 2026-09-23 | KB §5.2 versus §§5.1, 13 and 15 report access | Owner resolution | Allow delegated grants: `reports.read` authorizes report queries/pages and `reports.export` authorizes export creation/download, without requiring manager-role membership. | Backend guards, report routes and negative-access tests use explicit grants; manager seed retains both grants. |
| 00.03 | 2026-09-23 | KB §5.2 delegation versus §5.1 manager-only backup health | Owner resolution | GET `/admin/operations` and its page require protected system-manager membership **and** `operations.read`; a custom role with the grant alone is insufficient. | Backend checks both conditions before probing health or reading the status manifest; the frontend mirrors the guard; negative grant-only tests are required. |
| 00.04 | 2026-09-24 | KB §6 order customer fields and AT04 | Owner change | Customer name and mobile are required to create an order and to save draft edits. Blank or missing values must be rejected. Existing historical orders remain readable. | Editor shows required fields; API DTO and service reject missing values; OpenAPI and AT04 checks follow this amended rule. |
| 00.05 | 2026-09-24 | KB §5.2 versus §15 catalog administration | Owner resolution | Enable frontend catalog item management for accounts with the explicit `catalog.manage` grant. The seeded system manager has this grant, and a custom role may receive it under §5.2. | Backend management reads and commands require the live grant; order creators may still read only active priced items. Browser and backend tests cover creation, validation, delegation and order selection. |
| 00.06 | 2026-09-26 | KB §10 and AT20 independent tasks | Owner change | Every new task selects one or more saved items from one order created by the task creator. Each order item can be used in a task creation once, even if the draft task is deleted. The task uses the saved order item's identity, quantity, specifications and amount. | Link and claim tables enforce ownership, one-order grouping, single use and order-line immutability. The task editor selects available lines; task/order details show the link. Technicians do not receive commercial amounts without an order-read grant. Historical standalone tasks remain readable. Integration and browser tests cover the new contract. |
| 00.07 | 2026-09-26 | KB §5.2 versus §15 company settings administration | Owner resolution | Any authenticated account with the current `settings.manage` grant may read and update company settings and access approved logo assets, including a manager or a custom-role delegate. | Backend rechecks live grants on every company and logo request; the frontend route and navigation use the same grant. Existing version, snapshot and logo approval controls remain in force. |
| 00.08 | 2026-09-26 | Main page and account settings | Owner change | Replace the welcome card with six selectable analytics from a set of 15. Each user sees only records they may currently read; own-read order/task grants count only records created by that user. Monthly sales count orders both created and paid from the first day of the current Riyadh month through now, excluding currently refunded orders. | Versioned per-user choices and scoped backend aggregates; permission loss removes unavailable metrics from the effective selection. Backend integration, API contract, frontend and browser tests cover the behavior. |
| 00.09 | 2026-09-27 | Backup page storage figures | Owner clarification | Show the actual total capacity of the Windows partition containing the approved backup repository and the space available for a new backup. Keep the upload filesystem measurement separately identified. | A protected host measurement reports partition total/free and available space after configured reserve and shared-partition staging allowance. The manager page displays the source partition and freshness, and never substitutes upload capacity when the backup measurement is missing or stale. |
| 00.10 | 2026-09-27 | KB §13 backup operations and D13 restore button | Owner change | Add manager Backup and Restore buttons. Restore first verifies the current published snapshot in isolation. Publish a new backup as current only after it completes and passes repository, complete restore, recovery file hashes, and a temporary isolated database restore with schema and core count checks; preserve the previous good copy on failure. | Protected manager routes queue only fixed host actions, CSRF and a single active slot. The approved scheduled host worker consumes requests. Retention keeps at least two recent production snapshots. A full database/app drill and any live cutover remain separate host procedures. Backend, browser, status, retention and disposable database restore tests cover the contract. |
| 00.11 | 2026-09-27 | KB §8 documents on orders | Owner change | Offer an invoice before payment completion and an إيصال after payment completion. Remove سند القبض as a current user-facing document name. A new invoice cannot be issued after payment. | The order print selector follows financial state, issuance is checked again under the backend order lock, and new receipts use the versioned `receipt-v3` template headed إيصال. Existing immutable receipt snapshots and cached PDFs retain their original bytes for historical integrity. |
| 00.12 | 2026-09-27 | KB §11.2 task item filenames | Owner change | Name every order-item-linked task file `itemName[-width][-length]`, omitting unavailable dimensions. | The backend derives the public task-detail/download name from the immutable saved order line and preserves the original extension. Uploaded original names and opaque storage keys remain intact; historical task-wide files without an item link retain their original names. Unit and database integration tests verify formatting, saved detail and protected download headers. |
| 00.13 | 2026-09-27 | Catalogue AA37 acrylic specifications | Owner change | `اكريليك` has mutually exclusive 6 mm, 8 mm, and 10 mm thickness choices that price the catalogue unit at 2×, 2.7×, and 3× respectively. | V41 adds percentage rules of +100%, +170%, and +200% to an exclusive `ACRYLIC_THICKNESS` group and increments the item version. The server validates selected option ownership and exclusivity and snapshots the applied amount and label in the order. Catalogue reads and order creation retain their existing authenticated grant checks. |
| 00.14 | 2026-09-27 | Task creation from order items | Owner change | A new task may bind items only from an order that is partially or fully paid. Unpaid and refunded orders must not provide selectable items or be accepted at task save. Existing task links remain historical if an order is refunded later. | The picker and item endpoint filter payment state; task save checks status while locking the order; V43 enforces the rule for direct database links. Acceptance tests cover both allowed states and both rejected states. |
| 00.15 | 2026-09-27 | KB §8–9 payment and document lifecycle; supersedes the final-document part of 00.11 | Owner change | Record partial payments against the existing order number without creating another order or items. Issue a separate receipt for every partial payment immediately. Make the full-order tax-invoice preview printable when the balance reaches zero. | V42 allows immutable installments and `PARTIALLY_PAID`; the backend locks and checks the remaining balance, allocates net/VAT cents, and creates one document per event. The New Order page has a completion mode, and order detail/report views expose cumulative paid and remaining. Integration tests cover installments, document snapshots, idempotency, concurrency and reporting. |
| 00.16 | 2026-09-27 | Payment follow-up | Owner change | Add a dedicated Payment Tracking page for managers and cashiers to follow partially paid orders and contact customers about the balance. | The page reads the backend-scoped `PARTIALLY_PAID` order list using the seeded `orders.read.all` grant held by both roles. It shows phone, total, paid and remaining amounts, and links to payment history. Only accounts with `payments.confirm` see the action to record a new payment. The page refreshes on a timer and on relevant order events. |
| 00.17 | 2026-09-27 | Complaints | Owner change | Any signed-in user may send a complaint with a choice to hide their name from the manager, one of ten business categories, title, body and optional files. A protected manager with the new `complaints.read` permission reviews complaints and downloads their files. | V44 stores immutable complaints and links verified uploads. The authenticated uploader remains in restricted storage metadata for ownership and incident investigation; manager API responses hide that identity when anonymous. The existing upload size and file-format policy applies, with at most ten attachments. |
| 00.18 | 2026-09-27 | First-use and later password changes; supersedes I020 length default | Owner change | A new password requires 8–128 characters, at least one lowercase letter, one uppercase letter and one digit; symbols are optional. | Server and form enforce the same rule. Generated temporary and internal placeholder credentials satisfy it; stored existing credentials remain usable until changed. Authentication and policy tests cover valid and invalid examples. |

## Open source conflicts

These are not rule changes and must not be silently resolved:

- Report authorization: resolved by project-owner decision 00.02 above. Explicit `reports.read` and `reports.export` grants may be delegated; granting one does not imply the other.
- Catalog authorization: resolved by project-owner decision 00.05 above. The explicit `catalog.manage` grant authorizes management; catalog history and pricing invariants still apply.
- Company-settings authorization: resolved by project-owner decision 00.07 above. `settings.manage` alone authorizes current company settings and approved logo operations; it does not grant protected manager actions. Operations status is resolved by 00.03 above. Refunds and user/role administration remain manager-protected as explicitly required.

## 00.19 Development live restore and sole System Manager (29 September 2026)

The owner directed a development-only live replacement from the latest verified backup, with the web entry point closed to users throughout verification and cutover, a protected pre-restore copy, health-gated reopening and recovery to prior data on failure. The owner also directed that only one account hold the protected `SYSTEM_MANAGER` role, selecting `admin@test.com` for the current development installation. The role is unique at the database level; backup and restore APIs continue to require protected role membership and `operations.read`. Production live cutover remains a separate host recovery procedure.

## 00.20 Complete user API action audit (30 September 2026)

The owner requested a complete record of user actions and an admin-only log page. V48 records every `/api/v1` request attempt before dispatch and its result separately, including denied and failed calls. The system stores bounded identity, route, source, timing and outcome metadata without secret-bearing bodies or query strings. An unavailable audit store blocks dispatch; an interrupted result leaves the immutable attempt visible. The new read API and Arabic page require both protected `SYSTEM_MANAGER` membership and `audit.read`. User-facing business actions occur through these APIs, so the record covers server-observable actions; client-only cosmetic interactions and host commands outside the web application are outside this request log.
