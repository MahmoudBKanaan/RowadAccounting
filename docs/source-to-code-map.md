# ROWAD source-to-code map

This map follows the frozen KB. The first table and chronological notes retain
their point-in-time implementation history; in particular the table is the
02.02 baseline, not the present release status. Use the 17.04 handover matrix
at the end for the current operator-facing paths and verified boundaries.

| KB area | Backend owner | Frontend owner | Status |
| --- | --- | --- | --- |
| §5 roles, sessions, authorization | `backend/src/main/java/com/rowad/identity/` | `frontend/src/app/`, `frontend/src/features/admin/` | Spring Session store, live-grant `AuthorizationPolicy`, login and protected user/role routes implemented; business routes pending; 00.02 report delegation unresolved |
| §6 catalog and settings | `backend/src/main/java/com/rowad/catalog/` | `frontend/src/features/catalog/`, `frontend/src/features/admin/` | Scaffold |
| §7 orders/prices/VAT | `backend/src/main/java/com/rowad/orders/` | `frontend/src/features/orders/` | Schema/mapping and order eligibility policy; command API still pending |
| §8 invoices/receipts/PDF | `backend/src/main/java/com/rowad/documents/` | `frontend/src/features/orders/` | Scaffold |
| §9 payments/refunds | `backend/src/main/java/com/rowad/payments/` | `frontend/src/features/orders/` | Scaffold |
| §§10–11 tasks/uploads/files | `backend/src/main/java/com/rowad/tasks/` | `frontend/src/features/tasks/` | V5 schema/mappings, task eligibility, upload, protected download, start and terminal APIs plus connected queue/execution UI implemented; real staff/host acceptance pending |
| §13 reports | `backend/src/main/java/com/rowad/reporting/` | `frontend/src/features/reports/` | V6 report-job schema/mapping only; access rule blocked by 00.02 |
| §16 notifications/SSE | `backend/src/main/java/com/rowad/notifications/` | `frontend/src/app/` | V6 durable event schema/mapping; SSE delivery pending |
| §§18–19 health/backup operations | `backend/src/main/java/com/rowad/operations/` | `frontend/src/features/admin/` | Loopback readiness and V6 maintenance/idempotency schema; backup/host gate blocked |
| §16 HTTP API | Module controllers under their owners | Shared same-origin client under `frontend/src/shared/` | No business API or client query; Vite development proxy only |
| §17 security | `identity`, per-module guards, `deployment/` | Session/route guards in `frontend/src/app/` | Frontend router only; authentication/route guards not implemented |
| §§18–19 Compose/TLS/recovery | `deployment/`, `release/` | — | Templates only; no production Compose |
| §20/§21 acceptance | `backend/src/test/`, `tests/e2e/` | `frontend/tests/`, `tests/e2e/` | Local runner covers DB bootstrap, frontend and synthetic browser contexts; real AT/NFR unrun |

Future schema migrations belong in
`backend/src/main/resources/db/migration/`. V1 installs Spring Session tables;
V2 installs identity, immutable brand assets and the company singleton; V3
installs catalog categories/items, the exact order sequence and order/line
snapshots; V4 installs invoice/receipt snapshots and payment/refund events.
Java mappings live in `backend/src/main/java/com/rowad/{identity,catalog,orders,documents,payments}/`.
Username normalization lives in `identity`.
**No complete business schema or production readiness is claimed**.
Backend integration tests must use disposable real PostgreSQL, not H2; browser
authorization/concurrency tests require independent sessions.

At 03.01, `backend/src/test/java/com/rowad/IdentityMigrationTests.java`
checks uniqueness, brand immutability and runtime DDL denial against PostgreSQL.
Permission/role seeds and report access remain pending authorization decisions;
no report route is enabled.

At 03.02, `backend/src/test/java/com/rowad/CatalogOrderMigrationTests.java`
checks Arabic historical snapshots, catalog price gating, financial constraints,
deferred totals, state guards, sequence definition and excluded order-task
linkage. Order commands and invoices still need their own implementations.

At 03.03, `backend/src/test/java/com/rowad/FinancialMigrationTests.java`
checks unique financial actions, reciprocal invoice linkage, actor FKs, full
amount/state constraints and renderer-only PDF cache updates. Issuance,
payment/refund, PDF generation and print endpoints still need service/API work.

At 03.04, `backend/src/test/java/com/rowad/TaskAttachmentMigrationTests.java`
checks independent task numbering, seven copied option labels, verified-file
attachment provenance, temporary upload metadata and task lifecycle guards.
Physical file finalization, authenticated upload/download and technician claim
services remain pending; a file metadata row alone is not proof of disk bytes.

At 03.05, `backend/src/test/java/com/rowad/OperationalStateMigrationTests.java`
checks event ordering/scopes, durable document and report jobs, immutable
request identity, maintenance lease shape, actor/operation/key uniqueness and
committed event/job visibility after replacing the application context.
Workers, maintenance write gates, SSE replay and report access remain pending.

At 03.06, `backend/src/main/resources/db/migration/V7__business_number_sequence_contract.sql`
checks the V3/V4/V5 sequence definitions without resetting their counters.
`backend/src/main/java/com/rowad/operations/BusinessNumberAllocator.java`
allocates from fixed namespaces, and the order/document/task number services
expose creation-only allocation methods. `orders/OrderNumber.java` serializes
an already persisted order number as an eight-digit JSON string.
`backend/src/test/java/com/rowad/BusinessNumberSequenceTests.java` checks
first value, concurrency, rollback gaps, separate namespaces and isolated
exhaustion against disposable PostgreSQL. Order creation and recovery
high-water reconciliation are not yet implemented.

At 03.07, `backend/src/main/resources/db/migration/V8__financial_integrity_guards.sql`
closes issued-unpaid line and same-statement payment-transition editing gaps,
pins the KB's 15% line-rate snapshot, and rejects unrelated locked-order
metadata edits. V3/V4 still own the core check constraints, deferred money and
financial-state triggers, immutable document/event triggers, and runtime
grants. `backend/src/test/java/com/rowad/DatabaseIntegrityTests.java` attempts
invalid inserts, updates, deletes and commits using the actual runtime role.
These database guards are defense in depth; actor authorization, locking and
command idempotency are still future service/API work.

At 03.08, `backend/src/main/resources/db/migration/V9__task_and_history_guards.sql`
requires Created on task insertion, tightens claimed-task metadata updates,
and asserts that the database runtime role is not a migration/schema admin.
V2-V6 retain their task lifecycle, child immutability, foreign-key and
historical-document/brand protections. `backend/src/test/java/com/rowad/TaskIntegrityTests.java`
uses direct runtime-role SQL for invalid task states/transitions and referenced
versus safely deletable records. Identity-aware claim/close authorization and
the eventual host recovery credential remain outside this schema step.

Implementation decisions and conflicts: `docs/implementation-decisions.md`.
At 03.09, `backend/src/main/resources/db/migration/V10__query_indexes.sql`
adds complementary actor/line/task indexes without replacing V3–V6 core KB
14.4 indexes. `V11__initial_seeds.sql` adds 26 permissions, four default
role matrices and 30 inactive/unpriced starter items; V2/V5 retain company and
task-option seed ownership. `docs/data-model.txt` maps tables, query indexes,
seed provenance and provisional I013 catalog classifications.
`backend/src/test/java/com/rowad/CompleteSchemaTests.java` checks fresh
seeds, runtime limits, index eligibility and isolated V9-to-V11 upgrade.
Validation contract: `docs/validation-contract.txt`.
Progress/evidence: `docs/progress.txt` and `docs/evidence/`.

At 04.01, `backend/src/main/java/com/rowad/shared/api/` owns the Arabic
error DTO and handlers, server-issued request IDs, exact decimal/UTC response
values, pagination envelope, request DTOs and `OpenApiCatalog`. The generated
`docs/openapi.yaml` lists all KB 15.2 operations as planned or blocked; it is
not an enabled business router. `shared/validation/` owns typed page/order
filters, safe sort/LIKE bindings, code-point checks, command-header parsing
and allowed discounts. `deployment/scripts/generate-openapi.ps1` regenerates
the artifact offline. `ApiContractTests` verifies serialization/validation
and the generated artifact; `ApiSecurityIntegrationTests` checks actual HTTP
denials on disposable PostgreSQL. The active/selectable `GET /catalog/items`
route is now implemented by `catalog/CatalogController` and `CatalogService`
for order creators or protected managers, backed by `CatalogRepository`.
Technician-only sessions cannot receive catalog prices. The `includeInactive` view and catalog write
routes are wired but fail closed in `CatalogManageAccess` pending the 00.02
catalog delegation decision. Report/settings/operations routes remain blocked.

At 02.03, `frontend/src/app/` owns the Arabic RTL shell, declarative router and
TanStack Query provider. `frontend/src/shared/forms/` contains an Arabic Zod
message helper for future React Hook Form screens. The exact npm lock is
`frontend/package-lock.json`; the 02.01 pnpm lock was retired under I008.

At 02.04, `deployment/compose.dev.yaml` defines only the disposable
`rowad-dev` web/app/db stack. `deployment/nginx/dev.conf` owns the loopback
HTTPS same-origin `/api/` proxy; `deployment/postgres/dev-init/` creates
separate dev migrator/runtime roles; `deployment/scripts/` holds the dev-only
certificate generator and private readiness probe. This is not the production
deployment and its end-to-end container path is not yet verified.

At 02.05, `deployment/scripts/test.ps1` runs the local test suites and writes
ignored reports under `tests/evidence/`. `backend/src/test/java/com/rowad/testing/`
guards the real disposable PostgreSQL integration target before migrations.
`tests/e2e/` holds the exact Playwright lock, four synthetic role-context smoke
test and test-only account fixture shape. Actual authenticated cross-role
browser tests remain pending identity implementation.

At 02.06, `deployment/scripts/build.ps1` uses the offline local test runner and
fresh backend package to publish the generated `release/out/` jar, static web
bundle, sanitized test summary and SHA-256 manifest. `release/manifest.template.json`
defines the metadata shape; `release/README.txt` records the future image
export/import boundary. The build is not a production release.

At 04.02, `identity/SessionActor` and `identity/AuthorizationPolicy` resolve
the actor from the authenticated server session and live database role grants.
`orders/OrderPolicy` and `tasks/TaskPolicy` supply action names, Arabic denial
reasons and enforceable lifecycle decisions. `identity/PolicyCommandGuard`
requires an existing transaction and locks a current row before evaluating a
command; `identity/ScopedReadService` applies own/all SQL predicates to
order/task lists and details, task-file references and invoice/receipt
references. `PolicyDecisionTests` and `PolicyIntegrationTests` test these
boundaries against a disposable PostgreSQL database. No business controller
or real login is enabled; reporting remains blocked pending 00.02.

At 04.03, `shared/commands/` owns canonical request hashing, fixed operation
names/minimum grants and the transaction-bound idempotency claim/replay result.
`shared/concurrency/` owns transaction-mandatory order row locking and the
atomic task-claim primitive. `CommandContractTests` and
`CommandTransactionIntegrationTests` exercise those primitives with
disposable PostgreSQL and remove their exact test fixtures afterward. The
financial and task-close business services do not yet exist, so this is not
an end-to-end release of create/issue/pay/refund/start/close routes.

At 04.04, `notifications/DomainEventWriter` inserts minimal task/order
events inside a mandatory business transaction. V12's trigger atomically
creates the corresponding `event_dispatch` row. `notifications/EventDispatcher`
claims committed rows with PostgreSQL leases, acknowledges transport hand-off
or schedules retry; `EventDispatchWorker` polls only when a real
`EventDeliveryGateway` is installed. `EventRecipientPolicy` rechecks current
role membership, active user, read grant and entity ownership for a candidate
recipient. `EventOutboxIntegrationTests` verifies rollback, commit visibility,
retry, expired-lease recovery and recipient revocation on disposable PostgreSQL.
No business service calls the writer and no SSE transport exists yet.

At 04.05, `operations/BusinessMutationInterceptor` holds the maintenance
singleton's shared row lock through each admitted business transaction.
`operations/MaintenanceService` owns durable prepare/heartbeat/phase/release
and controlled recovery, while `LocalWorkRegistry` drains longer local work.
`LocalMaintenanceControl` supplies a secret-authenticated container-loopback
operator route omitted by Nginx. Current idempotent commands, task claim,
event writer and dispatcher use the gate/registry. `MaintenanceBarrierIntegrationTests`
verify draining, stale-lease blocking and local-control authentication.
Future upload/render/report/cleanup services and the host backup script are
not present, so this is not a fully released write barrier.

At 04.06, `shared/api/RequestIdFilter` issues opaque IDs and manages MDC;
`shared/logging/SafeFailureLogger` records only diagnostic codes and route
templates for API failures. `operations/ClockMonitor` observes host-clock
movement and app/DB skew without altering business timestamps.
`operations/HealthService` supplies internal business readiness and a
sanitized local summary exposed only through authenticated
`LocalMaintenanceControl`. `logback-spring.xml` defines local production app
rotation. `SafeFailureLoggerTests`, `ClockMonitorTests`, `HealthServiceTests`
and maintenance HTTP integration tests cover these boundaries. The public
manager operations route remains blocked pending 00.02.

At 05.01, `identity/PasswordService` uses explicit BCrypt cost 12.
`identity/BootstrapManagerInitializer` atomically creates the protected first
manager and consumes V13's durable `manager_bootstrap` marker. The explicit
`bootstrap-manager` local command in `RowadApplication` reads a protected file;
normal startup never calls it. `InitialCredentialService` implements the
24-hour first-change transaction; `AuthorizationPolicy` denies ordinary work
while `must_change_password` is true. Isolated-schema and password tests prove
the database behavior. HTTP login/change-password and real-host credential
file handling remain unreleased.

At 05.02, `identity/SecurityConfig` configures JDBC-backed sessions,
Secure/HttpOnly/SameSite=Lax cookies and CSRF on browser mutations.
`identity/AuthController` and `AuthenticationService` implement CSRF, login,
logout, current user and password change. `SessionPolicy` plus its security
filter enforce 60-minute human inactivity and 12-hour absolute expiry,
classifying SSE/background traffic separately. `frontend/src/shared/api/client.ts`
keeps CSRF in memory and sends same-origin requests. HTTPS integration tests
use a disposable certificate; the actual SSE endpoint and production proxy
remain later work.

At 05.03, V14 stores per-username/IP throttle buckets and the reset-only
one-use credential marker. `identity/LoginThrottle` applies generic Arabic
failure and 429 handling to the login controller. `PasswordResetService`
and `UserAdminController` deliver a protected manager reset over
local HTTPS; `InitialCredentialService` clears temporary-credential state.
`SessionRevocationService` increments authorization versions and cancels
registered long-lived responses, while `SessionPolicyFilter` checks current
identity on every request. `IdentityAdministrationService` is the guarded
mutation path for disable/role/grant commands, preserving last-manager
and InProgress-task restrictions. Actual SSE/download stream registration
remains later work.

At 05.04, `identity/UserAdminService` implements versioned manager-only staff
list/create/edit/delete-or-deactivate transactions with normalized username,
one-or-more role validation, temporary credentials, last-manager and historical
reference protection. `UserAdminController` exposes those routes; the reset
route delegates to `PasswordResetService`.
`frontend/src/features/admin/users/` contains the Arabic session-guarded list,
multi-role editor and confirmation/credential dialogs. The HTTPS API tests
use disposable PostgreSQL; the browser UI test uses simulated API responses,
so an integrated real-staff LAN trial remains a release gate.

At 05.05, the V11 seed migration supplies explicit, inheritance-free grants
for the four KB roles. `identity/ImplementedPermissions` fixes the released
26-key catalog. `RoleAdminService` and `RoleAdminController` expose protected
manager role CRUD, Arabic labels, grant replacement and permission listing.
`IdentityAdministrationService` checks last-manager, refund-scope and active
technician protections under locks and revokes sessions after grant changes.
`frontend/src/features/admin/roles/` contains the Arabic role/grant editor;
the existing user editor consumes the role listing for multi-role selection.

At 05.06, `identity/AdministrationSafetyService` owns the transactional
protected-manager row lock, post-lock reauthorization, last-usable-manager
check and InProgress assignee checks. The user, role and low-level identity
services call it under their mutation transactions. `AdminConcurrencyTests`
exercises competing account/role/grant changes against disposable PostgreSQL.
The later task-claim command must coordinate on the same technician user-row
lock; no task takeover route has been added.

At 05.07, `frontend/src/app/SessionProvider.tsx` and `session.ts` own startup
`/auth/me`, login/logout/password-change state, grant-based navigation and
sensitive client-state cleanup. `routeGuards.tsx` and the Arabic auth pages
provide login, forced password change, account settings and access-denied
presentation. `identity/AuthController.MeResponse` supplies current effective
grants and protected manager membership; `AuthorizationPolicy` and the admin
services remain authoritative. `tests/e2e/real-auth.spec.mjs` exercises four
isolated browsers through a local HTTPS proxy to the actual Spring backend
and disposable PostgreSQL, while the previous admin browser tests retain
simulated responses for focused editor interactions.

At 05.08, `identity/AuthorizationITTests` checks the exact KB role matrix,
all 26 seeded permission keys, six role/combination identities, protected
manager guards, scoped reads and command ownership/lifecycle rules against
disposable PostgreSQL. `tests/e2e/auth-and-roles.spec.ts` uses six separate
real HTTPS browser sessions to verify the effective grants and protected
admin API boundary. `AuthHttpIntegrationTests` supplies expiry, CSRF,
password-change/reset and revocation evidence; `AdminConcurrencyTests`
supplies last-manager and task-continuity races. The local test runner
requires these suites to execute. Unimplemented business routes remain
closed, including undecided reporting.

At 06.01, `frontend/src/app/Layout.tsx` owns the authenticated RTL shell;
`frontend/src/shared/i18n/ar.ts` centralizes the exact business vocabulary
present in KB §§3.2, 10.1 and 12.1; `frontend/src/shared/styles/tokens.css`
holds the approximate UI-only colors and local Almarai font faces. The
approved-logo manifest in `frontend/src/shared/assets/brand.ts` intentionally
has no graphic paths until owner-approved exports are supplied. The browser
test checks language/direction, local font, shell colors and no remote
requests; the captured manager/users view permits operational-table visual
review. Brand artwork, its measured clear space and monochrome print variant
remain blocked by missing LogoSpecs.pdf/original files.

At 06.02, `frontend/src/shared/forms/Fields.tsx` and
`ConfirmationDialog.tsx` own reusable Arabic controls and confirmation;
`frontend/src/shared/format/digits.ts`, `phone.ts`, `money.ts`, `dates.ts`,
`orderNumber.ts` and `identifiers.tsx` own numeric input normalization,
optional mobile parsing/display, exact-string money presentation, Riyadh
Gregorian dates and LTR isolation. Staff/role editors are the first real
consumers. The order/task screens must later adopt these controls without
trusting client-side financial calculations or claiming persistence from a
formatter test alone.

At 06.03, `frontend/src/shared/filters/` owns URL-backed, debounced list
filters and allowlisted extras; `frontend/src/shared/tables/` owns validated
server pagination, Arabic feedback and keyboard-focusable table results.
`frontend/src/shared/components/` owns status-with-icon, summary/detail,
attachment, read-only and action-availability primitives. The manager staff
list is the first wired consumer; its data comes from the server-scoped admin
API, and TanStack Query passes cancellation through the shared API client.
`tests/e2e/users.spec.mjs` checks the UI behaviors; the real-auth browser test
checks protected denial. Order/task detail routes must later connect the
shared primitives to real scoped API responses and protected downloads.

At 06.04, `frontend/src/shared/api/commands.ts` owns immutable in-memory
command intents, idempotency keys, explicit same-key reconciliation and exact
If-Match headers. `frontend/src/shared/api/connection.ts` and the existing
API client classify availability and preserve the pre-dispatch versus
uncertain-after-dispatch boundary. `ConnectionBanner.tsx` presents Arabic
offline/maintenance and outcome messages; the staff and role editors disable
writes without dropping their in-memory drafts. `AuthController.MeResponse`
adds a safe maintenanceActive flag, backed by `MaintenanceService.status()`;
no backup control route is exposed to the LAN. The new command unit test
simulates post-commit response loss; actual order/payment/task screens must
later use this layer and prove the real PostgreSQL command outcome.

At 06.05, `frontend/src/app/router.tsx` registers the KB screen inventory;
`routeGuards.tsx` and `routePolicy.ts` gate placeholder routes by current
session grants while the backend remains the only future data-scope authority.
`frontend/src/features/dashboard/DashboardPage.tsx` owns the role-specific
home, no-data placeholders and disputed-policy blocked message. The sidebar
uses the same grant families; report/company/operations navigation is
disabled pending 00.02, while catalog links to an explicitly blocked editor
shell. `tests/e2e/auth-and-roles.spec.ts`
checks direct route access and that a seeded technician makes no financial
API request. Real summaries and work queues remain downstream integrations.

At 06.06, `frontend/src/shared/forms/useDialogFocus.ts` and
`ManagedDialog.tsx` centralize modal keyboard/focus handling; the existing
confirmation, staff, role and one-time credential dialogs use them. The
login/password forms own Arabic validation rather than native browser
constraint bubbles, and `SearchFilter.tsx` owns an Arabic clear control.
`tests/e2e/arabic-shell.spec.ts` audits installed Edge and Chrome in en-US
locale against local HTTPS; `docs/arabic-ui-review.txt` records current
manual screenshots and explicit re-audit triggers for not-yet-built controls.

At 07.02, `backend/src/main/java/com/rowad/orders/OrderLineSnapshotService.java`
locks a selectable catalog item and its category within an order transaction,
checks the observed price/version and returns copied identity, label, unit,
kind, category and gross price values. Its refresh-candidate path first locks
and authorizes the eligible creator's draft through `PolicyCommandGuard` but
does not mutate existing lines. V15 stores the verified catalog version for
new lines; old lines remain null because their original version is unknown.
`CatalogHistoryITTests` proves linked-item retirement, unchanged line/category
snapshots and unchanged issued invoice snapshots on disposable PostgreSQL.
The real order-create/edit command and recalculated explicit refresh remain
future work; no extra refresh endpoint was invented outside Appendix C.

At 07.03, `frontend/src/features/catalog/catalogApi.ts` binds list/category
queries and versioned POST/PUT/DELETE to the real catalog routes.
`CatalogList.tsx` and `CatalogEditor.tsx` provide the Arabic search, server
status filter, category/kind/unit/inclusive-price form, activation, safe
retirement confirmation and conflict/uncertain-response handling. The
supporting read route and server-side active/inactive filters live in
`CatalogController`, `CatalogService` and `CatalogRepository`. Management
still fails closed through `CatalogManageAccess` until 00.02 is decided;
the order-entry picker is future work.

At 07.04, `backend/src/main/java/com/rowad/catalog/CompanySettingsService.java`
and `CompanySettingsRepository.java` hold the versioned singleton settings
commands; `CompanyAdminController.java` exposes the documented GET/PUT path
but `CompanySettingsAccess.java` denies production access until 00.02.
`backend/src/main/java/com/rowad/documents/CompanySnapshotInput.java` is
the copied issue-time value for future invoice/receipt commands. It never
resolves old documents from current settings. Disposable PostgreSQL tests
in `CompanySettingsIntegrationTests` insert old/new invoice and receipt
snapshot fixtures around an approved test-only change; the actual issue
command and renderer remain pending.

At 07.05, `SafeLogoPng.java` and `ApprovedLogoPolicy.java` validate static
PNG bytes and an external owner-approval checksum list before
`BrandAssetService.java` stores an immutable, variant-versioned asset and
changes the singleton company pointer. `BrandAssetAdminController.java`
provides the protected raw PNG upload and active-image GET routes;
`BrandAssetRepository.java` holds their database access. The production
authorization gate remains closed under 00.02. `CompanyLogoEditor.tsx` and
`companyApi.ts` show the authenticated active-logo preview and versioned
upload controls on the company screen. `CompanySettingsIntegrationTests.java`
uses only test-approved disposable PNGs to verify rejection, replay,
versioning and historical document references; the real approved artwork,
guide-based spacing review and invoice/receipt renderer remain pending.

At 07.06, `frontend/src/features/admin/company/CompanySettingsEditor.tsx`
edits the current company identity/optional contacts through the versioned
GET/PUT transport in `features/company/companyApi.ts`; it requires an explicit
address-change acknowledgement and retains a draft for manual conflict review.
`CompanyPage.tsx` presents it alongside the 07.05 active-logo control and
future-document notice. `CatalogCompanySliceIntegrationTests.java` exercises
TEST-ONLY manager configuration, priced seed activation, employee catalog
read/order-line snapshot, retirement and safe unused-item deletion on the
disposable database. `tests/e2e/catalog-and-company.spec.ts` checks real HTTPS
403 boundaries and a clearly mocked form-only browser interaction. The
production management gates remain closed under 00.02, and order-entry UI is
not yet implemented.

`CatalogItemRequest.java` is the strict decimal-string wire DTO for catalog
POST/PUT, replacing direct JSON binding to `BigDecimal`; the controller
converts it before the unchanged catalog business validation. `OpenApiCatalog`
documents that request shape.

At 08.01, `backend/src/main/java/com/rowad/orders/pricing/` contains
`PricingInput`, `OrderPricingService`, `PricedLine`, `PricedOrder` and
`PricingException`.
The calculator is pure BigDecimal logic and consumes caller-verified catalog
values without querying the database. It rounds each line and whole-order
discount HALF_UP, allocates exact cents by largest fractional remainder and
line position, then sums per-line net/VAT/gross. `OrderPricingServiceTests`
exercise the KB examples, bounds, zero-rounded rejection and 100-line
reconciliation. The future order command must resolve and lock the catalog
snapshots before invoking it and persist its returned values atomically.

At 08.02, `orders/pricing/PricingModeResolver` converts untrusted line
selections into locked, version-verified catalog snapshots and `PricingInput`.
It uses `OrderLineSnapshotService` for new and explicit-refresh selections,
and reads existing order-line snapshots for saved draft lines. It rejects
catalog price overrides and invalid mode/discount combinations, provides an
explicit mode-switch preview, and returns both priced totals and corresponding
snapshots for a later atomic order command. `PricingModeResolverITTests` runs
these cases against disposable PostgreSQL. No order HTTP route or persistence
command has been released by this backend slice.

At 08.03, `orders/pricing/DiscountAllocator` calculates the whole-order
HALF_UP discount and distributes its exact cents using integer rational
shares, descending fractional remainder and original line-position ties.
`orders/pricing/TaxCalculator` rounds each unit-price × quantity line gross
HALF_UP and extracts net/VAT from each positive discounted inclusive gross.
`OrderPricingService` composes these two pure components and sums stored-line
results; there is no independent order-wide VAT calculation.
`DiscountAllocatorAndTaxCalculatorTests` plus the existing
`OrderPricingServiceTests` verify cent reconciliation and zero-line rejection.

At 08.04, `OrderPricingServiceTests` adds the full 115.00/80.00 worked
amounts, all allowed discount rates, repeated decimal-string signatures and
exact maximum-total/one-cent-over tests. `DiscountAllocatorTests` directly
checks the four allowed rates and invalid allocation inputs. The earlier
component tests continue to cover tie positions, fractional 100-line cases
and independent per-line inclusive VAT reconciliation. These prices exist in
tests only and are not catalog seed values or suggested agency prices.

At 08.05, `orders/OrderPreviewController` exposes authenticated,
CSRF-protected POST `/api/v1/orders/preview`; `orders/OrderDraftResolver`
maps a selection-only request through `PricingModeResolver` to decimal-string
line/order results with catalog versions. Strict JSON binding rejects invented
totals and creator IDs. The service has no order-number or financial-write
dependency. `frontend/src/features/orders/OrderPreviewPage.tsx` selects a
testable active item; `PriceSummary.tsx` debounces and aborts stale previews,
showing only a server response matching the current draft and explicitly
marking it unsaved. `OrderPreviewIntegrationTests`, the frontend API test and
the browser preview test cover this slice. The full order editor and save
command remain later instructions.

At 09.01, `orders/OrderController` exposes CSRF-protected POST
`/api/v1/orders` with `Idempotency-Key`. `orders/OrderService` builds the
normalized request hash, invokes transaction-bound `IdempotencyService`,
resolves locked catalog snapshots through `PricingModeResolver`, allocates
the separate eight-digit order sequence, inserts the pending aggregate via
`orders/OrderRepository`, and writes `ORDER_CREATED` in the same commit.
`OrderPolicy` supplies saved-result action hints; `SecurityConfig` and
`OpenApiCatalog` expose only the create route, not later order read/edit
routes. `OrderCreationIntegrationTests` and `tests/e2e/order-create.spec.ts`
cover committed PostgreSQL state and real HTTPS role/replay boundaries.

At 09.02, `orders/OrderQueryService` serves SQL-scoped paginated summaries
and direct details with saved line snapshots, invoice issue metadata and
financial actor/time provenance. `shared/validation/OrderListQuery` parses
bounded filters, including item and issue state, and `orders/OrderController`
exposes GET `/api/v1/orders` and `/api/v1/orders/{id}`. The existing
`identity/ScopedReadService` keeps equivalent own/all predicates for its
policy-layer reads. `OrderQueryIntegrationTests` and
`tests/e2e/order-reads.spec.ts` verify database and real-HTTPS ownership.

At 09.03, `orders/OrderUpdateRequest` defines the restricted edit payload.
`orders/OrderController` accepts versioned PUT `/api/v1/orders/{id}`;
`PolicyCommandGuard` locks and checks ownership, grants, pending/unissued
state and version inside the transaction. `PricingModeResolver` reuses saved
line snapshots unless the creator explicitly refreshes them, and verifies
current catalog versions for new lines. `orders/OrderRepository` atomically
replaces the eligible draft aggregate while retaining saved line UUIDs;
`orders/OrderService` writes `ORDER_UPDATED` in that same transaction.
`OrderUpdateIntegrationTests` and
`tests/e2e/order-update.spec.ts` exercise the contract on disposable data.

At 09.04, `orders/OrderService.delete` enters the maintenance barrier, locks
and checks the same order policy as other commands, then calls the guarded
`orders/OrderRepository.deleteDraft` and writes `ORDER_DELETED` in one
transaction. Existing database triggers and document/payment FKs remain the
historical backstop. `orders/OrderController` exposes versioned DELETE
`/api/v1/orders/{id}` with 204 after commit. `EventRecipientPolicy` rechecks
the deleted-event owner against current active/order-read grants without
joining the removed aggregate. `frontend/features/orders/OrderDetailPage`
loads the real detail/action hints and uses the shared Arabic destructive
confirmation; `orderDeleteApi` sends CSRF and `If-Match` through the shared
client. `OrderDeleteIntegrationTests` and `tests/e2e/order-delete.spec.ts`
cover deletion, non-recycled numbers and denial/race boundaries.

At 09.05, `frontend/features/orders/OrderEditor` and `OrderLinesEditor`
provide the Arabic controlled create/edit form. `ordersApi` sends versioned
updates, while `CommandIntent` sends idempotent creates and retains an
uncertain command for explicit same-key reconciliation. `OrderPreviewRequest`
and `OrderDraftResolver` accept an optional eligible order/version and saved
line IDs, so edit previews use saved snapshots without writing business state.
`OrderDetailPage` shows committed line/order amounts and edit availability.
`tests/e2e/order-editor.spec.ts` covers the browser flow with two test-only
catalog items.

At 09.06, `frontend/features/orders/OrdersPage` uses shared URL filters and
pagination against server-scoped `GET /api/v1/orders`; list rows deliberately
have no edit/delete controls because summary results do not include policy
hints. `OrderDetail` renders persisted buyer, actor, timestamp, invoice state,
line and money snapshots from `GET /api/v1/orders/{id}`. `OrderActionBar` uses
the backend action hints plus the locked-state invariant for owner edit/delete,
and displays five disabled document/financial slots until those services exist.
`tests/e2e/orders-page.spec.ts` checks list scope and UI action boundaries over
the disposable real-HTTPS service.

At 09.07, `OrderLifecycleITTests` checks preview-to-snapshot/SQL monetary
reconciliation, optional buyer fields and sequence gaps after rollback and
deletion. `OrderConcurrencyITTests` submits simultaneous real create commands
and races stale edits against test-only committed issuance/payment rows under
the order lock. Existing `BusinessNumberSequenceTests`, pricing tests and
order create/update/delete tests provide isolated zero/maximum sequence,
allocation, rounding and ownership coverage. `tests/e2e/orders.spec.ts`
exercises direct-request validation/tamper rejection and two browser sessions.
These SQL transitions are not a substitute for future issue/payment services.

At 10.01, `documents/OrderDocumentInput` is the validated copy of already
persisted commercial lines and totals; it excludes mutable payment state.
`InvoiceSnapshotFactory` and `ReceiptSnapshotFactory` build immutable JSON and
fully escaped, self-contained Arabic HTML. `DocumentTemplateV1` reads the
retained `documents/templates/v1` CSS and licensed Almarai font files and
embeds their exact bytes; `LogoSnapshotInput` verifies/copies the selected
approved PNG and embeds its bytes while preserving ID/version/checksum.
`DocumentSnapshotStore` inserts only issue-time snapshot fields within an
existing transaction and reloads stored HTML/JSON without querying current
company, catalog, user or logo rows. Existing V4 database guards keep these
fields immutable and permit bounded PDF/render-cache changes separately.
`DocumentSnapshotIntegrationTests` exercises both document types against
disposable PostgreSQL. The snapshot slice itself has no issue/payment side
effect; the invoice command is connected separately in 10.02.
`HistoricalSnapshotRendererProbe` is a test-only new-JVM reader run with no
application classes or template/asset resources on its classpath. It exports
the stored historical invoice and receipt HTML byte-for-byte after mutable
source changes; separate headless Edge processes verified that those same
stored documents render as A4 PDFs without the original server process.

At 10.02, `documents/InvoiceService` uses the existing `IdempotencyService`
transaction and `InvoiceIssueRepository` order-row lock. It rechecks own/all
issue access, reads persisted order lines, captures versioned company/logo
inputs, allocates the separate invoice number, inserts the immutable snapshot,
links and versions the order, and adds one `document_job` plus `INVOICE_ISSUED`
outbox event. `InvoiceIssueController` exposes only
`POST /api/v1/orders/{id}/invoice`; PDF rendering remains a later worker.
The document integration tests cover retries, different-key concurrency,
role denial, pending-payment preservation, and a failed-render cache with an
order that stays locked. The OpenAPI catalog records 201/200 outcomes.

At 10.03, `documents/InvoiceTemplateV2` and
`backend/src/main/resources/documents/invoice/v2/print.css` build the A4
Arabic invoice from the validated issue-time snapshots. The template embeds
the retained local Almarai bytes and selected approved PNG; the table header
repeats invoice/order/company identifiers and columns across pages, while the
page margin prints page/total numbering. The exact internal-document footer
is part of stored HTML. `low-ink.css` is retained but inactive pending an
owner-approved monochrome logo. `InvoiceTemplateV2Test` generates single- and
80-line test-only fixtures; the PDF QA outputs are under
`tests/evidence/invoice-v2-test-only` and are not production documents.

At 10.04, `documents.render.TrustedSnapshotHtmlPolicy` validates the retained
version/type and disallows active markup, unapproved references and CSS
imports. `LocalPdfRenderer` is one app-owned executor with one waiting slot;
it passes the stored HTML to a one-shot child JVM, enforces a deadline, kills
descendants on timeout and returns only PDF bytes/checksum/identity.
`LocalPdfRenderProcess` uses Playwright Java 1.63.0 and matching Chromium,
JavaScript off, a fully offline browser context and request abortion. It has
no HTTP route or database access. The Maven shade classifier packages its
local helper, while the canonical `backend/Dockerfile` prepares Linux Chromium
and native libraries during the connected image build. The build wrapper stages
that recipe and the helper into the release bundle. `LocalPdfRendererTest`
covers policy and worker bounds;
`LocalPdfRenderIntegrationTest` exercises actual local Chromium when the
packaged helper and browser are available.

At 10.05, `documents/DocumentRepository` durably claims one due/expired
`document_job` using row locks and a claim token. It updates only the PDF
cache fields on the same invoice/receipt row, and commits success/failure
with the job state in one transaction. `DocumentJobWorker` uses the retained
snapshot, `LocalWorkRegistry` maintenance admission, and the existing bounded
`DocumentPdfRenderer`; it never calls issuance or number allocation.
`DocumentRenderService` and `DocumentRenderController` expose scoped status
and explicit retry of the same exhausted job. `OpenApiCatalog` documents the
five-attempt/backoff/lease contract. Disposable PostgreSQL tests cover lost
claims, stale tokens, retry exhaustion, same-record cache persistence and
receipt/owner scope. Actual app/Chromium kill and Linux host tests remain
release-gate evidence gaps.
The order-detail `DocumentRenderStatus` view reads only the scoped status API,
shows the KB failure message and requeues only when the existing job is
eligible.

At 10.06, `documents/DocumentQueryService` reads cached PDF bytes from the
existing invoice/receipt only after current-session own/all authorization
and an order-creator predicate in SQL. `DocumentPdfController` serves those
bytes through authenticated no-store inline PDF routes; pending and failed
cache states return distinct Arabic 409 errors. `SecurityConfig` admits only
the explicit document routes and leaves other unknown APIs denied. The order
detail exposes nullable receipt identity from a real payment/receipt join;
`DocumentRenderStatus` uses the shared read-only `PdfView` to open the authenticated PDF in a new tab only when
READY, while `OrderActionBar` keeps pre-issuance print disabled. No print code
calls issue, payment, numbering or renderer services.

At 10.07, `frontend/features/orders/InvoiceActions` applies the existing
`invoices.issue.own/all` presentation check and shows the exact irreversible
Arabic warning with saved server totals. It submits the existing backend
issue endpoint through a retained `CommandIntent`; an uncertain response
refreshes the order and can only be reconciled with the same key. The issued
order is fetched again and remains locked independent of PDF rendering.
`shared/documents/PdfView` is a read-only link to the authenticated cached-PDF
GET; `DocumentRenderStatus` displays preparing/error/retry state and only
shows that link after READY. Browser coverage deliberately loses the first
issue response, then checks one invoice identity and financially inert PDF
reads against disposable PostgreSQL/HTTPS. `identity/SecurityConfig` now
explicitly admits the authenticated invoice POST route; the issue service
still independently enforces its own/all grant and order state.

At 10.08, `documents/ReceiptTemplateV2` and `ReceiptSnapshotFactory` create a
retained Arabic A4 receipt for the complete confirmed amount. The exact KB
acknowledgement is visually distinct; order/customer/cashier/time and the
internal receipt number are frozen, while an invoice reference is present
only if supplied at snapshot creation. `TrustedSnapshotHtmlPolicy` accepts
both historical receipt-v1 and current receipt-v2 snapshots. `InvoiceIT`
cover the one/100-line invoice boundary, repeated headers, local assets and
receipt reference semantics. `DocumentSnapshotIntegrationTests` change
company, logo, catalog and actor data, then simulate an upgraded renderer
retrying failed invoice and receipt jobs from persisted HTML. Native Chromium,
Poppler raster review and searchable-text extraction cover the generated
test-only PDFs. Actual payment/receipt creation is implemented at 11.01.

At 11.01, `payments/PaymentService` executes `payments.confirm` through the
transactional `IdempotencyService`, then locks and rechecks the order through
`PaymentRepository`. It accepts no monetary or payment-method request DTO: the
controller rejects every nonempty body, while the service copies the persisted
order net/VAT/gross totals and authenticated cashier/time. One transaction
inserts the immutable full `order_payment`, receipt-v2 snapshot and receipt,
changes the order to PAID, queues the existing durable receipt renderer, writes
the minimal ORDER_PAID event and completes the command result. PostgreSQL's
deferred financial triggers remain the final guard against paid-without-payment
or payment-without-receipt state. `PaymentIntegrationTests` cover permission,
state, invoice-before/after semantics, replay and simultaneous clicks against
real PostgreSQL; `tests/e2e/payments.spec.ts` exercises the actual CSRF-protected
HTTPS route with independent employee, cashier and manager sessions.

At 11.02, `payments/RefundController`, `RefundService` and `RefundRepository`
implement the one full-refund command. The command uses the existing protected
manager authorization rule and transactional idempotency layer, locks the PAID
order, and copies the original immutable payment's exact net/VAT/gross values;
the caller can supply only an optional validated note. The refund insert,
PAID-to-REFUNDED version transition, ORDER_REFUNDED event and recorded result
commit together, while the order, payment, invoice and receipt are retained.
Existing unique, immutable and deferred database guards reject partial,
duplicate, reversed or inconsistent state. `RefundIntegrationTests` cover
protected membership, copied-grant denial, replay/concurrency and rollback on
real PostgreSQL; `tests/e2e/refunds.spec.ts` covers the strict JSON/CSRF route
and retained financial history over the real local HTTPS stack.

At 11.03, `payments/ReceiptCreationService` isolates receipt creation from the
payment command and freezes the optional invoice identity visible under the
payment-time order lock. Payment-before-invoice therefore creates a receipt
whose invoice reference stays absent; later issuance neither rewrites its
snapshot nor patches its immutable `invoice_id`. `documents/InvoiceService`
admits PAID unissued orders but rejects REFUNDED orders, preserving independent
chronology without adding another financial state. `orders/OrderQueryService`
returns retained invoice, payment, receipt and refund identities plus actor
display names. `OrderDetail` presents the Arabic refunded state, manager/time,
amount and note while the existing authenticated document query continues to
serve original cached PDFs. PostgreSQL integration tests cover both ordering
paths, direct-link immutability and post-refund PDF access; the real-HTTPS
`payment-chronology.spec.ts` and `refunds.spec.ts` verify the connected flows.

At 11.04, `frontend/features/orders/PaymentActions` presents the complete
server-saved gross amount and manual/external receipt warning only for a
pending order with `payments.confirm`; it sends no method or amount. The
screen-scoped `CommandIntent` retains its key after a lost response and offers
explicit same-key reconciliation. `RefundDialog` is limited to protected
manager membership plus `refunds.confirm` on a PAID order. It confirms the
original full payment and sends only an optional note. `OrderDetailPage`
refetches server-scoped detail and list state after either command, while
`OrderDetail` shows the resulting status, actor, server time, full amount and
retained receipt. An existing receipt's READY render status exposes only the
authenticated read-only PDF link through `DocumentRenderStatus`/`PdfView`;
there is no financial reversal, amount edit or print-side mutation. The
real-HTTPS `financial-actions.spec.ts` covers the cashier/manager UI boundary,
lost-response same-key reconciliation, authorized receipt link and retained
history after refund.

At 11.05, `payments/FinancialEventQuery` reads current saved-order status
totals separately from immutable payment/refund events by their own timestamps.
`reporting/FinancialReportQuery` converts inclusive Riyadh dates to a half-open
UTC interval. Both query paths use repeatable-read snapshots; the period result
can have negative net collections. No report route is opened while 00.02 is
unresolved. `FinancialEventQueryIntegrationTests` verifies the September
payment/October refund example and distinct pending/paid/refunded measures.

At 11.06, `payments/PaymentRefundConcurrencyITTests` races independent
payment, refund, invoice, edit and delete commands under real PostgreSQL row
locks. It also replays lost responses with the original key, rejects changed
refund-note payloads, probes protected manager membership, and attempts direct
rewrites of issued documents and financial event rows. The test exposed two
real issue/payment races: a locking statement could see the newly linked
invoice ID but not the joined invoice row in its original read snapshot, and
`CURRENT_TIMESTAMP` could predate a competing transaction's committed order
update. `PaymentRepository` now reads the invoice number in a fresh statement
after locking the order; `RefundRepository` similarly reads the original
payment after the lock. The invoice/payment/refund transitions use a monotonic
`GREATEST(updated_at,clock_timestamp())` value. `payments-refunds.spec.ts`
exercises competing commands and explicit cross-session same-key replays over
real HTTPS. `docs/financial-mistakes.txt` is the operator path for uncertain
or mistaken irreversible declarations; no cancellation or historical edit
route is introduced.

At 12.01, `tasks/files/UploadPolicy` owns the KB starter extension policy,
exact file/attachment limits, bounded stream copy and two-stream admission.
`UploadAdmissionFilter` reserves the slots before multipart parsing of the
upload route. Spring and development Nginx both allow 100,000,000 file
bytes plus separate multipart envelope overhead. The protected local override
template is under `deployment/templates/`. Agency samples and a full HTTPS
proxy transport test remain pending; see the 12.01 evidence.

At 12.02, `tasks/files/UploadController` exposes authenticated, CSRF-protected
single-file staging and owner-only cancellation. `TemporaryUploadService`
streams the actual bytes to an opaque-key staging path, persists the owner,
state and 24-hour expiry, and refuses to treat staging as final task attachment.
`V16__staged_upload_lifecycle.sql` adds an explicit `STAGED` state. The
global admission filter spans multipart parsing and disk copying; service
transactions also enter the maintenance write barrier. PostgreSQL and real
HTTPS tests exercise size, ownership, CSRF and cancellation.

At 12.03, `tasks/files/FilenamePolicy` validates and normalizes the submitted
display name, while `FileValidationService` classifies content, rejects known
active and executable payloads, copies bytes under an unrelated random staging
key, and computes SHA-256 during the bounded stream. `TemporaryUploadService`
persists the validated name, class, hash and measured byte count in the V17
columns only after validation succeeds. `FileValidationServiceTests` and
`TemporaryUploadIntegrationTests` cover safe synthetic designs, hostile names,
disguised executables, active SVG/PDF, ZIP entries and staging failure. Approved
agency samples remain required to verify actual native-format intake.

At 12.04, `V18__file_final_storage_key.sql` reserves a distinct final key on
each temporary upload. `tasks/files/FileStore` validates the staged bytes
against V17's size and SHA-256, forces the staged file, requires a same-volume
atomic move to a new UUID directory, then rehashes the final blob. The
`FileObjectRepository` inserts immutable metadata only after that move;
`TemporaryUploadService.finalize` commits the file object and `VERIFIED`
temporary reference together under the owner lock and maintenance gate. A
post-move database failure leaves a safe orphan recoverable by the retained
final key; it does not create a task attachment. Disposable PostgreSQL and
local Windows filesystem tests cover the crash boundary and exact checksum.

At 15.01, `reporting/ReportRegistry` defines the eight KB §13 / ROWAD.docx
Appendix E families with fixed Arabic column, summary, filter and date-basis
vocabularies. `ReportFilter` rejects unknown and cross-family query fields;
`ReportAuthorization` applies the owner's delegated `reports.read` and
`reports.export` decision. `ReportController` exposes the guarded GET path but
returns `REPORT_READ_NOT_READY` after validation until every family's real
reader is connected. `ReportResult` defines the eventual shared rows/totals/
filter/date/pagination shape. Frontend report routes display the registered
families and an explicit pending-data state.

At 12.05, `tasks/files/TaskAttachmentService` accepts only uploader-owned,
unexpired `VERIFIED` temporary IDs for new bindings, rechecks final blob
size/type/SHA-256, while retained file IDs
must already belong to the same task. It enforces the DESIGN minimum, the
ten-file maximum, supported kinds, positions and non-reuse, then consumes
new uploads in the same database transaction. `tasks/TaskDraftService`
integrates that binding with idempotent creation and versioned draft updates;
it invokes the existing internal finalizer for STAGED selections before
binding. Its update holds the parent task lock through commit so a technician claim
cannot make a post-start content change. No public task routes are released
by this internal slice. `TaskAttachmentBindingIntegrationTests` runs against
isolated disposable PostgreSQL and covers the claim/save race.

At 12.06, `identity/ScopedReadService.taskFile` resolves each file ID through
an attached parent task and current own/all task-read scope.
`tasks/files/FileDownloadController` streams the immutable original through `FileStore`
with attachment-only, UTF-8 filename and nosniff headers; no storage path is
public. `ThumbnailService` admits one timed decoding job and emits only
re-encoded, size-bounded PNG for PNG/JPEG sources after the 20-megapixel
dimension check. `tasks/TaskDetailService` and `TaskDetailController` expose
read-only authorized attachment metadata consumed by
`frontend/src/features/tasks/TaskAttachments.tsx` on the task detail screen. Isolated PostgreSQL,
HTTPS/session, decoder-bound and frontend tests are in the 12.06 evidence;
browser E2E and the actual host mount are not yet verified.

At 12.07, `frontend/src/shared/uploads/UploadField.tsx` and
`AttachmentList.tsx` stage one file at a time with Arabic category, byte
progress and cancellation/retry feedback through the CSRF-protected XHR
helper in `shared/api/client.ts`. `features/tasks/taskFiles.ts` keeps staged
IDs distinct from retained file IDs and builds the desired attachment set.
`TaskEditor.tsx` uses the existing command-intent key for create and If-Match
for edit; its locked-state presentation never substitutes for backend guards.
`tasks/TaskDetailController` releases draft POST/PUT and `TaskDetailService`
returns retained option codes so an attachment edit cannot erase them.
`FileDownloadIntegrationTests` now exercises real HTTPS stage/save/update/
download while `TaskAttachmentBindingIntegrationTests` covers transactional
owner and claim races. Actual staff files/browser/host mount remain pending.

At 12.08, `V19__file_cleanup_queue.sql` persists UUID-keyed staging/final
cleanup jobs. `tasks/files/FileCleanupWorker` expires temporary uploads in
bounded batches, rechecks owner/finalization and every task attachment before
physical deletion, and enters the maintenance write barrier. `FileStore`
deletes only known managed-key paths. `TaskDraftService` queues files during
eligible Created-task deletion; `TaskAttachmentService` queues removed files
during replacement. Isolated PostgreSQL/filesystem tests cover retained and
orphan files, row-lock and backup-lease races. The actual host mount remains
unverified.

At 12.09, `operations/StorageCapacityService` measures upload-volume
total/usable bytes, logical staged/final upload bytes and PostgreSQL database
size against provisional host/backup/database reserves. The
`tasks/files/UploadAdmissionFilter` refuses intake before multipart parsing,
and `TemporaryUploadService` rechecks before staging. `UploadController`
exposes only Arabic warning/admission level to authenticated task creators;
`frontend/src/shared/uploads/UploadField.tsx` shows the warning and disables
blocked intake. The shared XHR client describes network-loss staging as
uncertain, never as a saved task. Production multipart spooling is configured
on the upload mount and `FileStore` rejects an unsafe/different mount. Unit
and disposable integration tests cover threshold and
failure cases. Actual Docker/Windows and agreed agency-format measurements
remain pending.

At 13.01, `tasks/TaskDraftService.create` validates the task text and selected
codes, finalizes owner-owned DESIGN/MOCKUP uploads, allocates an independent
`T-` number, and commits the Created task, attachment references, option-label
snapshots, minimal event and idempotent result together. `TaskOptionService`
and `TaskOptionController` expose the seven active seeded Arabic choices to
task creators/editors. `TaskDraftService.replaceOptions` now preserves existing
label snapshots on Created-task edits rather than resampling renamed or
retired definitions. `frontend/src/features/tasks/TaskEditor.tsx` provides
multi-select checkboxes backed by the local option API. Disposable PostgreSQL
tests assert task creation without any sales-order mutation and exact saved
labels; a production browser/staff run remains separate from this slice's
disposable evidence.

At 13.02, `shared/validation/TaskListQuery` parses a strict filter set and
`tasks/TaskQueryService` applies task own/all scope in both count and row SQL.
An `EXISTS` option predicate prevents multi-option tasks from multiplying
list rows or totals. `TaskDetailService` keeps the scoped parent check and
returns saved option/file references, lifecycle and actor fields, and only
currently released draft-action hints. `ScopedReadService.taskFile` remains
the authorization gate for each later file download/thumbnail request.
`TaskDetailController` exposes the list and detail read routes; neither
query joins orders or returns money.

At 13.03, the existing `tasks/TaskDraftService.update/delete` and
`TaskDetailController` PUT/DELETE routes remain the sole draft-task mutation
path. `identity/PolicyCommandGuard.requireTask` takes the parent task row lock
and `TaskPolicy` enforces the creator, own-task grant, Created state and
expected version. `TaskAttachmentService.replace` verifies retained/new file
ownership and the required design; `FileCleanupWorker` queues removed/deleted
blobs only inside the task transaction and physically rechecks references
later. Disposable integration and HTTPS tests cover rollback after late
attachment rejection, manager/multi-role direct denials, technician-claim
races, permanent deletion and independent number non-reuse.

At 13.04, `tasks/TaskExecutionService.start` wraps
`shared/concurrency/AtomicTaskClaimer.claim` in `IdempotencyService`, then writes
the `TASK_STARTED` owner-scoped event and replayable result before the same
transaction commits. `TaskDetailController` exposes the CSRF-protected POST
start route without an assignee request body; `SecurityConfig` admits only an
authenticated session, and the service requires `tasks.start`. The guarded
update serializes with draft edit/delete locks, increments the task version,
and leaves a losing technician with an Arabic 409 and refreshable task detail.
Task detail now advertises START availability while COMPLETE/FAIL remain
unreleased at that stage. Disposable PostgreSQL and HTTPS tests cover competing accounts,
same-key replay, permission/CSRF denial, and multiple tasks for one technician.

At 13.05, `tasks/TaskExecutionService.complete/fail` locks the parent task,
enforces the exact assignee and grant through `TaskPolicy`, checks a fresh
server/database end instant against the retained start instant, and commits
the terminal state, version, `TASK_COMPLETED`/`TASK_FAILED` event and
idempotency result atomically. `operations/ClockMonitor` surfaces an impossible
end-before-start chronology. `TaskDetailController` exposes the separate
CSRF-protected POST routes; fail accepts only a validated, normalized reason.
`TaskDetailService` now advertises COMPLETE/FAIL availability for the
assigned InProgress technician. Disposable PostgreSQL and HTTPS tests cover
the close race, exact assignee, invalid reason, clock anomaly and replay.

At 13.06, `frontend/src/features/tasks/taskApi.ts` supplies the typed,
same-origin task list/detail and idempotent action inputs. `TaskQueue.tsx`
renders the four URL-backed state tabs, server pagination/search and personal
technician filter. `TaskEditor.tsx` keeps the live option and DESIGN/MOCKUP
staging/save flow; `TaskDetail.tsx` renders the saved detail and only
backend-permitted START/COMPLETE/FAIL controls with Arabic finality dialogs.
`TaskAttachments.tsx` retains protected downloads. The real-service browser
spec uses separate employee/technician contexts; no order or payment API is
queried by these task screens.

At 13.07, `TaskWorkflowITTests` and `TaskClaimConcurrencyITTests` use separate
marked disposable PostgreSQL schemas/file roots to verify all seven option
snapshots, four task states, creator/cashier/assignee scope, real start/edit/
attachment/terminal races, session revocation and historical identities.
`TaskAcceptanceScope` guards fixture creation and cleanup. `tests/e2e/tasks.spec.ts`
checks the same task boundary through real HTTPS browser sessions and direct
requests. The race suite exposed that `AtomicTaskClaimer` must take its
start/update timestamp after waiting on the task row; its guarded update now
uses `clock_timestamp()` rather than a transaction-start timestamp.

At 14.01, `notifications/EventStreamController` serves authenticated
`GET /api/v1/events` with a bounded per-tab SSE emitter registry, 20-second
comment heartbeats, optional `Last-Event-ID` replay and a fresh server-side
session check before each delivery pass. `EventQueryService` reads committed
minimal event columns only. `EventRecipientPolicy` rechecks current account,
recipient role and parent task/order read scope, including invoice-to-order
lookup, before a notice is sent. `TaskDraftService` writes a second
technician-role `TASK_CREATED` event in its create transaction. The dev Nginx
route disables response buffering. `tests/e2e/events.spec.ts` exercises real
employee/cashier/technician HTTPS sessions, task/financial isolation, invoice
lookup, malformed cursor and logout closure; it does not implement the later
client sound/reconnect feature.

At 14.02, `V20__event_retention_watermark.sql` records the durable delivery
boundary. `EventRetentionWorker` deletes only rows older than seven days in
maintenance-aware batches; `EventReplayService` distinguishes a valid cursor
from one before that boundary, including an empty queue. `EventStreamController`
accepts the native header or `after` query cursor and emits `replay-gap` before
live delivery when history is incomplete. `frontend/src/app/EventConnection.tsx`
owns one tab-local EventSource, a per-account `sessionStorage` cursor, bounded
reconnect and authorized query invalidation. Its background identity checks
cannot extend the human inactivity deadline. `EventReplayRetentionIntegrationTests`
uses only the marked disposable PostgreSQL environment.

At 14.03, `frontend/src/shared/events/EventProvider.tsx` owns permitted
React Query invalidation while the existing `app/EventConnection.tsx` remains
the single-tab SSE transport. `eventQueryPolicy.ts` maps order, invoice,
payment/refund and task event types to only matching permitted list/detail or
document-render cache keys; report/dashboard queries remain absent and blocked.
`SessionProvider` clears cache, intents and event position when `/auth/me`
observes a different account identity. `EventRecipientPolicy` also delivers
owner-tagged minimal notices to current all-read grantees; it still checks
each account/grant/parent entity before a send and leaves explicit user/role
recipient scopes targeted. `live-event-views.spec.ts` exercises separate
HTTPS workstations without page reloads or technician financial requests.

At 14.04, `frontend/src/shared/notifications/SoundManager.ts` holds tab-local
activation, Arabic feedback, role/creator-aware routing and event/entity
deduplication. `SoundActivation.tsx` exposes activation, test sound and the
cashier/manager opt-in for the currently open order. `EventConnection.tsx`
classifies replay using the backend `EventStreamController.Ready.highWater`
signal, while `EventProvider.tsx` keeps refresh and sound hints separate.
`sound-notifications.spec.ts` tests two HTTPS contexts with a test-only audio
spy and a forced SSE reconnect. Actual approved WAV assets and audible
target-PC evidence are still missing; 14.04 remains open.

At 14.05, the exact SSE route in `deployment/nginx/dev.conf` disables
buffering, caching and compression with 90-second proxy timeouts. The future
production proxy must copy these settings after actual LAN/TLS inputs exist.
`frontend/src/app/EventConnection.tsx` runs one EventSource per tab and starts
15-second polling after two consecutive stream failures; `eventTransport.ts`
and `ConnectionBanner.tsx` expose separate Arabic stream/API status.
`EventProvider.tsx` invalidates only mounted, currently permitted query keys;
all eligible API reads carry background activity and never feed sound state.
`tests/e2e/event-fallback.spec.ts` forces only SSE down behind disposable
HTTPS and verifies fallback/recovery, background headers and sound silence.

At 14.06, `tests/e2e/live-events.spec.ts` exercises the task and financial
lifecycles from separate authenticated HTTPS browser contexts, records local
visibility timing, checks technician event envelopes and financial-request
absence, revokes three open-stream accounts, and simulates backend loss during
a payment with same-key reconciliation. `notifications/EventAuthorizationIT`
rechecks recipient decisions after role and active-state changes on disposable
PostgreSQL. `docs/operator-live-notifications.md` describes sound activation,
browser limits and the actual LAN acceptance procedure. The distinct-PC and
physical audible checks still require the intended deployed clients.

At 15.02, `reporting/ReportPeriodResolver` converts inclusive Riyadh dates to
half-open UTC bounds and maps the 15.01 registry's explicit date bases to each
fixed family; absent date bounds remain unbounded, not silently reassigned to a
different timestamp. `ReportReadService` starts a fresh repeatable-read
transaction and derives summaries from the same complete row set it reads.
`ReportQueryRepository` uses an `EXISTS` item filter for whole-order register
totals, matching frozen `order_line` rows for product totals, and an `EXISTS`
option filter for distinct task rows. Product category filtering/grouping uses
the saved category UUID and Arabic label under decision I004, never a mutable
live category join. The read layer is independent of the separate 15.01 HTTP
result/pagination connection and does not change delegated report grants.

At 15.03, `reporting/OrderReportPredicate` builds bound, fixed whole-order
predicates, including an `EXISTS` item selection. `OrderRegisterQuery` reads
saved order rows and unpaged totals in one repeatable-read transaction.
`CurrentFinancialPositionQuery` reads current pending/paid/refunded order
states and recorded `order_refund` events, keeping refunded orders out of the
currently paid sum. `ReportController` dispatches these two fixed families;
the Arabic `OrderRegisterPage` and `CurrentFinancialPositionPage` display the
rows, summaries, active filters and date basis. `OrderPositionIntegrationTests`
checks saved-money reconciliation on disposable PostgreSQL, including a
discounted two-line order and a refunded order.

At 18.03, `deployment/compose.yaml` defines production web/app/db with a
single private-IP HTTPS publish, private Docker networking, a pre-created
external `rowad_pgdata` volume and scoped protected host binds. App readiness
depends on DB/Flyway health before web starts. The safe
`deployment/templates/production.env.example` requires approved app/web OCI
digests and reserved host IP; absent values stop Compose interpolation.
`docs/evidence/18.03-compose-verification.txt` records offline Compose model
validation and remaining live-host prerequisites.

At 18.01, the locked offline frontend build produces `frontend/dist`, which
`deployment/scripts/build.ps1` stages as `release/out/web` with
`deployment/web.Dockerfile` and `deployment/nginx/production.conf`. The
Dockerfile copies only this generated static bundle into a digest-pinned
Nginx base and runs as UID 101. The production proxy serves the SPA over the
sole container HTTPS port 8443, forwards only versioned app APIs, gives SSE
its own unbuffered route, and blocks maintenance/diagnostic paths. The
disposable browser/container check is `tests/e2e/web-image.spec.ts` with
`tests/e2e/fixtures/web-proxy-upstream.mjs`; its mock upstream proves the
proxy contract, not a production app/db/LAN acceptance run.

At 18.04, `deployment/compose.yaml` records the app/DB/web memory limits,
Hikari pool maximum and conservative PostgreSQL connection, buffer, work-memory
and durability settings. `deployment/compose.cpu-trial.yaml` contains opt-in
CPU quotas; `docs/resource-test-plan.txt` defines the whole-Windows/WSL/Docker
test matrix and the untested 256 MiB one-shot maintenance budget. Runtime
capacity remains a host acceptance gate while the Linux engine is unavailable.

At 15.04, `reporting/PaymentRefundActivityQuery` unions the original
`order_payment` and `order_refund` identities and attributes each event to
its own timestamp and confirming actor. Gross collections and refund
outflow remain separate, allowing signed negative net movement in a
refund-only period. `EmployeeSalesQuery` selects whole orders with explicit
creation/issue date basis and creator, current-state and item predicates;
it groups created/issued/current financial components by `created_by`, not
the cashier or manager who confirmed a later event. Both queries use fresh
repeatable-read snapshots. `PaymentRefundActivityPage` and
`EmployeeSalesPage` expose the Arabic views. The September/October fixture
in `FinancialEventQueryIntegrationTests` proves independent periods and
creator/actor attribution; `report-financial.spec.ts` covers the live route
and view flow.

At 15.05, `reporting/ProductServiceQuery` reads historical `order_line`
snapshots through `ReportQueryRepository`, applies item/category filters to
matching lines, groups by saved item/category/name/unit, and reports quantities
per unit alongside allocated discount/net/VAT/gross. `InternalVatQuery`
requires an explicit issue or event date basis. It displays original issued
order/document values, payment allocations, refund allocations and current
non-refunded issued values as separate measures. The event basis selects
invoices touched by actual payment/refund events in the period; only event
allocations use those event timestamps. Refunds do not remove the original
invoice record or get subtracted twice from current value. Both families
have guarded controller dispatch and Arabic pages that label the VAT data as
internal operational information, not a statutory return. The disposable
PostgreSQL report tests check cross-month refunds, matching discounted lines,
mixed units and original/current VAT reconciliation.

At 15.06, `reporting/TaskReportSource` selects each saved task once with
snapshotted application option labels and bound creation/start/finish filters.
`TaskOverviewQuery` derives distinct state and creator counts, overlapping
option groups, failed reasons, and per-task queue/execution durations from
that snapshot. `TechnicianActivityQuery` computes started/completed/failed/
active counts and mean/median execution seconds per technician; active work
has no completed execution duration. Both endpoints use fresh repeatable-read
transactions and the existing delegated `reports.read` guard. Arabic pages
display filtered rows, groups, durations and empty states.

At 15.07, `frontend/src/features/reports/ReportsPage.tsx` unifies selection
and presentation of all eight authorized read APIs. `reportSchema.ts` fixes
each family's supported filters and date bases; `ReportFilters.tsx` stores
applied filters in the URL and preserves only compatible period inputs when
switching families. `ReportTable.tsx` renders the backend's labelled columns,
and `ReportChart.tsx` draws simple signed, labelled bars from the same
authorized totals. TanStack Query consumes the request abort signal so a
family/filter switch cancels stale reads. The route and query gate recheck
`reports.read`; the disabled PDF action awaits the Section 16 report-job
implementation and separately identifies `reports.export` access. The
current financial position response now includes its total order count.

At 17.01, `operations/OperationsController` requires protected system-manager
membership and `operations.read` under owner decision 00.03 before probing
status. `OperationsStatusService` combines sanitized readiness, clock and
storage-reserve measurements with `BackupStatusManifest`, a strict, bounded
reader of a fixed host-owned status file. Its original success timestamp
remains separate from later running/failed attempts and drives the 26-hour
overdue warning. `frontend/src/features/operations` displays Arabic read-only
states, with no download, restore, shell, diagnostic or Docker action.

## 17.04 operator handover: current implementation and evidence

These are repository-relative paths for the operator procedures in
`docs/operations-ar.txt` and the **non-executable draft**
`docs/recovery-ar.txt`. A source file or focused test is not evidence of a
completed production-host acceptance test; check `docs/progress.txt` for the
actual gate state.

| KB chapter / operational question | Implementation to inspect | Focused test or handover evidence |
| --- | --- | --- |
| §§5, 17.1, 24: login, roles, protected status | `backend/src/main/java/com/rowad/identity/AuthController.java`, `AuthorizationPolicy.java`; `frontend/src/features/auth/LoginPage.tsx`; `frontend/src/app/SessionProvider.tsx` | `backend/src/test/java/com/rowad/identity/AuthHttpIntegrationTests.java`, `tests/e2e/operations.spec.ts` |
| §§8–9, 24: issuance, print, payment/refund and irreversible history | `backend/src/main/java/com/rowad/documents/DocumentRenderService.java`, `payments/PaymentService.java`, `payments/RefundService.java`; `frontend/src/features/orders/DocumentRenderStatus.tsx`, `PaymentActions.tsx`, `RefundDialog.tsx`; `docs/financial-mistakes.txt` | `backend/src/test/java/com/rowad/payments/PaymentRefundConcurrencyITTests.java`, `tests/e2e/documents.spec.ts`, `tests/e2e/payments-refunds.spec.ts` |
| §§10–11, 24: shared task queue, claim and terminal outcomes | `backend/src/main/java/com/rowad/tasks/TaskExecutionService.java`; `frontend/src/features/tasks/TaskQueue.tsx`, `TaskDetail.tsx` | `backend/src/test/java/com/rowad/tasks/TaskClaimConcurrencyITTests.java`, `tests/e2e/tasks-ui.spec.ts` |
| §§16, 17.3: sound, live-update fallback and actual service loss | `frontend/src/shared/notifications/SoundActivation.tsx`, `SoundManager.ts`; `frontend/src/shared/components/ConnectionBanner.tsx`, `SystemStatusBanner.tsx`; `frontend/src/shared/api/connection.ts` | `frontend/tests/sound-manager.test.mjs`, `tests/e2e/sound-notifications.spec.ts`, `docs/operator-live-notifications.md` (physical audible LAN gate open) |
| §§17.2, 18–19: sanitized readiness, clock, storage and backup status | `backend/src/main/java/com/rowad/operations/OperationsStatusService.java`, `StorageCapacityService.java`, `backend/src/main/java/com/rowad/operations/HostStatusReader.java`, `BackupStatusManifest.java`, `SystemNoticeController.java`; `frontend/src/features/operations/OperationsPage.tsx` | `backend/src/test/java/com/rowad/operations/OperationsControllerTests.java`, `StorageCapacityServiceTests.java`, `HostStatusReaderTests.java`, `SystemNoticeControllerTests.java`; `docs/evidence/17.01-operations-status-verification.txt`, `docs/evidence/17.03-system-notices-verification.txt` |
| §§19.1–19.5: maintenance barrier and protected host tooling | `backend/src/main/java/com/rowad/operations/MaintenanceService.java`; `deployment/compose.yaml`, `deployment/scripts/Invoke-MaintenanceTool.ps1`; `docs/operator-operations-status.md`, `docs/operator-system-notices.md` | `backend/src/test/java/com/rowad/MaintenanceBarrierIntegrationTests.java`, `docs/evidence/17.02-maintenance-writer-inventory.txt`, `docs/evidence/18.07-maintenance-tools-verification.txt`; full backup/restore orchestration not implemented |
| §§18.4, 19, 20–21: installation, startup, backup/restore and acceptance | `deployment/scripts/setup.ps1`, `deployment/scripts/start.ps1`, `deployment/scripts/package-release.ps1`, dump-only `backup.ps1`, `Backup-DumpStage.ps1`, `deployment/maintenance-entrypoint.sh`; `restore.ps1` and complete production backup stages remain absent | `docs/install-ar.txt`, `docs/startup-ar.txt`, `docs/evidence/19.03-startup-verification.txt`, `docs/evidence/20.04-dump-verification.txt`, `tests/evidence/offline-install/README.txt`, `docs/release-gate.txt`, `docs/recovery-ar.txt`; second-operator install, WAN-disconnected cold start, cold reboot and backup/restore drill remain open |
| §19.04: host script exit/status/binary safety | `deployment/scripts/common.ps1`, `setup.ps1`, `backup.ps1`, `Initialize-ProductionHostFiles.ps1` | `test-fixtures/script-logging-19.04/verify.ps1`, `docs/evidence/19.04-script-safety-verification.txt`; start and full backup integration remain open |

There is no public host-control route: the production proxy
`deployment/nginx/production.conf` excludes internal/actuator paths, and
`frontend/src/features/operations/OperationsPage.tsx` is status-only. The
protected local application log location is defined by
`backend/src/main/resources/logback-spring.xml` and the
`ROWAD_HOST_LOG_ROOT` mount in `deployment/compose.yaml`; this is not a
client diagnostics endpoint.

At 20.02, `backup.ps1` and `Backup-Preflight.ps1` use the shared
`common.ps1` host mutex, protected run records and atomic backup status
manifest. Preflight verifies protected credentials, local paths, capacity,
healthy app/database services, PostgreSQL readiness, idle maintenance and
no running recovery/retention record. A unique protected staging directory
belongs to each admitted run. The previous `lastSuccessfulAtUtc` and
separate last-good record survive failures; preflight never claims a backup.
`tests/release/backup-preflight.Tests.ps1` proves prerequisite failures,
overlap refusal and a healthy disposable preflight. The production backup
pipeline is still gated after preflight; see 20.02 evidence.

At 20.03, `deployment/scripts/backup.ps1` owns a Windows host mutex, the
container-local maintenance lease and a cancellable 30-second heartbeat.
`Invoke-LocalMaintenanceControl.ps1` restricts operations to fixed loopback
paths and expands the protected key only inside the app container. The script
requires `QUIESCED`, blocked writes, its own owner ID and zero active local
work before a copy; a disposable-only probe advances through SNAPSHOTTING and
VERIFYING, then releases only after the synchronous reader stops. A separate
`rowad-barrier-test` app/database proved an authenticated upload gets Arabic
503 during the copy while an authenticated read works. The custom-format dump
stage is implemented and disposable-proven, but restic and actual host
recovery-set verification remain open, so 20.03 is partial.

At 20.05, `backup.ps1 -RecoverySetOnly`, `Build-RecoveryManifest.ps1`, the
maintenance `references` and exact-list `backup` operations, and
`restore-transient-metadata.sql` define the full recovery inventory under
the held write barrier. The builder checks each finalized task-file hash,
DB-held document/brand counts, protected config copies and the matching
offline release identity. `tests/release/recovery-references.Tests.ps1` and
`recovery-manifest.Tests.ps1` cover a disposable PostgreSQL export, tamper
rejection and a restic snapshot that excludes transient paths. Production
snapshot/restore integration remains open; see 20.05 evidence.

At 20.06, `backup.ps1 -SnapshotOnce`, `Backup-ResticStage.ps1`, the maintenance
`snapshot-files` operation and `Backup-Preflight.ps1` publish a successful
snapshot identity/cutoff only after exact-list restic completion and safe
lease release. `BackupStatusManifest.java` accepts the sanitized verification
level without claiming a restore drill. `tests/release/backup-status-restic.Tests.ps1`
proves disposable snapshot listing and last-good preservation; see
`docs/evidence/20.06-restic-snapshot-verification.txt`. Production execution
and full restore validation remain open.

At 20.08, `scheduled-backup.ps1`, `retention.ps1`,
`Register-BackupSchedule.ps1` and `scheduled-restore-drill.ps1` define the
guarded daily/logon, weekly check and monthly drill task boundaries. The
maintenance entrypoint applies production-tagged 14/8/12 retention only after
a successful snapshot, under the shared host mutex. The disposable policy
probe is `tests/release/retention-policy.Tests.ps1`; the Arabic operator guide
is `docs/backup-schedule-ar.txt`. Real task registration and the full restore
drill are blocked by missing approved host/config/repository and Section 21.

At 20.09, `BackupStatusManifest.java` exposes the server-calculated age of the
actual last success, and `OperationsPage.tsx` shows it with failed-attempt and
26-hour warnings. `BackupStatusManifestTests.java`,
`tests/release/backup-status-restic.Tests.ps1`,
`tests/release/backup-duration-probe.ps1` and
`tests/evidence/backup/duration-probe.json` cover status boundaries, prior
snapshot readability after dependency faults, and a synthetic timing/growth
probe. See `docs/evidence/20.09-backup-health-failures.txt` for remaining
real dump/restic interruption, write-pause and scheduler acceptance gaps.

At 21.01, `restore.ps1` dispatches an explicit staging parameter set to
`Restore-Stage.ps1` while preserving its sequence-reconciliation mode.
`Invoke-MaintenanceTool.ps1` and `maintenance-entrypoint.sh` restore the exact
selected snapshot into a fresh isolated mount. `start.ps1` shares the host
mutex and refuses the protected restore-active marker, so staged recovery
cannot silently restart the live app writer. `tests/release/restore-stage.Tests.ps1`
proves disposable isolated staging, untouched source and rejection of live or
populated targets. Full production manifest/volume verification remains open;
see `docs/evidence/21.01-restore-selection-staging.txt`.

At 20.01, `deployment/scripts/backup.ps1 -ConfigPath ... -InitializeRepository`
calls `Initialize-BackupRepository.ps1`: it reads the invoking account's
Windows Desktop Known Folder, rejects cloud/reparse/nonlocal paths, checks
protected ACLs and the pinned restic executable, initializes only a new local
`نسخ_رواد_الاحتياطية` repository and writes a separate protected recovery
secret plus a path-approval record. `tests/release/backup-repository.Tests.ps1`
proves cloud refusal, disposable initialization, recovery-secret unlock and
reinitialization refusal. The real Desktop remains OneDrive, so the production
repository and named recovery custodian remain open; see
`docs/backup-repository-ar.txt` and 20.01 evidence.

At 22.06, `tests/release/Invoke-ReleaseGateAudit.ps1` checks the Section
00-21 integration status inventory, all 50 AT/15 NFR release-bound ledger
rows, and the release gate before release approval.
`tests/release/release-gate-audit.Tests.ps1` covers a complete
fixture and rejection of open items and unrun criteria. The current audit is
BLOCKED; `tests/evidence/RELEASE-UNASSIGNED/22.06-gate-audit.json` lists each
outstanding item. `release/dev-20260923-validated-2` verifies as a development
bundle only and predates subsequent source changes. No source commit, final
image/schema freeze, exact-package offline install, or recovery pass is claimed.
