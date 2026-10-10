# Rowad — System Knowledge Base
## Arabic-only order, payment-status and production-task management

**Revision:** 2.1 — current-implementation baseline; optional-scope documentation correction  
**Date:** 4 October 2026  
**Source:** `rowad(7).zip`  
**Status:** Source-reconciled documentation; not a production test certificate.  
**Authority:** Latest explicit user requirements → current executable implementation → supporting documentation where consistent.  
**Deployment:** Local Windows / Docker Desktop Linux containers / authenticated LAN / persistent PostgreSQL and finalized files.

This revision supersedes the contradictory functional rules and amendments in `KNOWLEDGE_BASE(8).md` and the archive's older KB. It preserves the implemented application and identifies defects separately. An unimplemented historical KB feature is not automatically a required production addition. The companion ToDo list uses the same baseline.

## Contents

1. Authority, scope and current requirements
2. Implemented defaults and ambiguity resolutions
3. Company details and Arabic presentation
4. Architecture and technology decisions
5. Roles, permissions and authorization
6. Order lifecycle, customer data and numbering
7. Prices, dimensions, discounts and VAT calculations
8. Quotation, invoice-preview, issuance, printing and receipts
9. Installment payment confirmation and full refunds
10. Order-linked tasks, ownership and state transitions
11. Attachments and Adobe-format handling
12. Screens, interactions, complaints and visual identity
13. Dashboard analytics and report definitions
14. Database schema and integrity rules
15. API contract
16. Live updates and sound notifications
17. Security and offline behavior
18. Host deployment and resource budget
19. Persistence, daily backup and recovery
20. Nonfunctional verification and acceptance targets
21. Acceptance tests
22. Release work and repository structure
23. Current catalog seeds and commercial configuration
24. Operational procedures and release gates
25. Decision reconciliation, limitations and source references
26. Optional future scope

---

# 1. Authority, scope and current requirements

## 1.1 Source precedence

**The latest explicit user instructions take precedence; the current implementation then takes precedence over the old KB.** For this revision, the implementation is the source, configuration, and migration chain extracted from `rowad(7).zip`, including its nested `backend.zip`, `frontend.zip`, `tests.zip`, and `tests/e2e.zip`. Tests, comments, README files, old decision entries and generated API descriptions support investigation but do not override executable behavior.

This is an **as-implemented knowledge base**, not a specification requiring the code to catch up with every historical proposal. A difference from the old KB is documentation drift unless an independent defect is demonstrated. No feature becomes a mandatory go-live task merely because an old amendment describes it. A future owner-directed feature change must be explicitly scoped, implemented, migrated where needed, and tested.

The source baseline and required production qualification are separate. A feature can exist in source without having passed production testing. A demonstrated backup defect is documented as a defect, not accepted as the desired recovery behavior. The accompanying numbered ToDo list distinguishes corrections, verification, deployment configuration, operations, and optional future work.

## 1.2 Purpose and deployment boundary

ROWAD is an Arabic-only local order, financial-status and production-task application for شركة رواد التقدم للدعاية و الإعلان. Employees create priced customer orders; authorized cashiers record externally received full or partial payments; production tasks consume eligible saved order lines; technicians claim and close tasks; managers administer users and review prices, complaints and operations.

The intended deployment remains **one Windows host running Docker Desktop Linux containers, accessed by authenticated LAN browsers, with persistent PostgreSQL and finalized files**. No public domain, cloud hosting, payment gateway or Internet service is an application-runtime prerequisite. The supplied documents' planning workload is approximately ten simultaneous users, 100 orders/day and 50 tasks/day; these are planning inputs, not measured production capacity.

The code is not a general ledger, inventory system or completed fiscal-invoicing integration. It records payment declarations; it does not move money or independently verify settlement. Its locally generated tax-invoice-style preview is not evidence of clearance/reporting. Existing official accounting/invoicing remains outside this application's implemented capability.

## 1.3 Implemented capability map

| Area | Current implementation |
| --- | --- |
| UI | React Arabic/RTL application with authenticated routing and local assets. |
| Orders | Required customer name and Saudi mobile for current create/update requests; 1–100 lines; buyer/customer versus company billing fields; server-calculated prices and immutable snapshots where applicable. |
| Pricing | Legacy CATALOG/MANUAL paths plus configured mixed lines, count/centimetre dimensions, priced catalog options, and 0/5/10-percent discounts. See section 7 for the two different discount algorithms. |
| Financial states | `PENDING_PAYMENT`, `PARTIALLY_PAID`, `PAID`, `REFUNDED`. |
| Payments | Multiple exact positive installments on one order; no more than the remaining balance; one receipt record per payment. Full remaining payment is supported. |
| Documents | Unpaid quotation, installment receipt, full-order tax-invoice preview on final payment, retained legacy invoice issuance and document-render/retry APIs. |
| Production | New HTTP-created tasks require saved unclaimed lines from one creator-owned partially/fully paid order, a delivery-hours value, and at least one design attachment. |
| Reviews | Manual-price flags, manager ACCEPT/INVESTIGATE decisions, separate review revisions, and retained `order_review_event` history. |
| Complaints | Any ordinary authenticated user can submit; creators read their own complaints; authorized protected managers review/decide with a required reply. Anonymous display suppresses the creator name, not server-side identity storage. |
| Administration | Multiple roles per user; explicit permissions; protected-manager checks for sensitive actions; at least one active manager retained. Multiple manager accounts are permitted. |
| Analytics | Eight implemented report families; delegated report grants; six chosen dashboard metrics from a permission-filtered catalog of fifteen. |
| Updates | Durable event/SSE infrastructure and local sounds; partial-payment tracking also polls every 15 seconds. A partial installment does not currently emit a payment event. |
| Operations | Production Compose, external `rowad_pgdata`, host-controlled backup queue, isolated restore verification, offline release/recovery scripts. Known recovery defects remain in section 19. |

Sources: [S01–S18], with implementation details in the corresponding sections.

## 1.4 Not implemented, excluded, or separately scoped

There is no completed payment gateway, payment-method capture, partial refund, payment reversal, inventory, purchasing, supplier ledger, profit accounting, bank reconciliation, customer portal, delivery-order state machine, technician reassignment, task reopening/cancellation state, WhatsApp/email/SMS integration, or statutory clearance/reporting connector in this baseline.

The current baseline permits multiple protected managers while retaining the last usable active manager, records order-review and financial provenance, and exposes BACKUP plus isolated RESTORE_VERIFY. Proposed future additions are recorded only in optional section 26; they do not create current release-completion demands.

---

# 2. Implemented defaults and ambiguity resolutions

These entries replace the old D01–D20 design defaults. They describe the source, not newly imposed requirements. Host-specific values remain subject to qualification and the actual protected deployment configuration.

| ID | Current behavior | Boundary |
| --- | --- | --- |
| D01 | Employees have own-order/task grants; cashiers have all-order/task read grants; technicians have task grants without ordinary order financial access. | Actual effective grants and ownership/state checks decide access. |
| D02 | Legacy invoice issue permissions remain for employee-own and cashier-all orders. | Normal print selection follows quotation/payment-document state; ordinary printing does not issue an invoice. |
| D03 | Commercial edits require creator permission, pending status, no invoice, no permanent task-line claim, and a matching version. | Deletion additionally rejects an order with price-review history. |
| D04 | A positive installment locks commercial content through non-pending status. | Full payment is not needed for this lock; final payment enables the full-order preview. |
| D05 | Whole-order MANUAL requires zero general discount. Configured CATALOG lines may contain manual line overrides. | A manual configured line must have zero line discount, but the general order discount still applies. |
| D06 | Configured quantities derive from integer count and centimetre length/width. | Linear metres: count × length / 100. Square metres: count × length × width / 10,000. |
| D07 | `MOCKUP` is a pre-production reference, not a completion-photo workflow. | Current linked-task files and application options are assigned to selected order lines. |
| D08 | Task attachments total 1–10 and include at least one `DESIGN`. | This is task-wide, not one design per selected line. Complaints allow 0–10 files. |
| D09 | Application options are snapshotted production instructions. | They do not change saved order prices; catalog pricing options are a separate mechanism. |
| D10 | Files are limited to 20,000,000 bytes; multipart requests to 21,000,000 bytes; two upload streams. | New size limits would require coordinated code/proxy/capacity changes. |
| D11 | Local A4/Arabic PDF generation and browser printing. | No printer driver integration or external rendering service. |
| D12 | Referenced identities/catalog records are protected from destructive historical removal. | Use the existing deletion/deactivation/retirement rules and test references added by later migrations. |
| D13 | Ordinary eligible business deletion is not a recycle-bin operation. | Protected managers have host backup and isolated restore-verification controls. |
| D14 | Current financial position includes collected installments and remaining partial balances. | Period collections/refunds use event dates rather than current order status alone. |
| D15 | Riyadh business time, UTC persistence, SAR values, Arabic UI, isolated LTR identifiers. | Existing historical empty customer fields are not permission to create new empty-customer orders. |
| D16 | Daily 03:00 schedule and 14-daily/8-weekly/12-monthly retention are existing operational defaults. | They are not proof that the schedule is installed or has run; preserve the implemented minimum latest production recovery points. |
| D17 | Production serves local HTTPS through Nginx. | Actual host IP, certificate trust, firewall and account startup must be verified. |
| D18 | Full-refund note is optional, limited to 1,000 characters after normalization; task failure reason is required. | Complaint accept/reject replies are required and limited to 2,000 characters. |
| D19 | Protect the `SYSTEM_MANAGER` role and the last usable active manager. | Multiple protected managers are allowed. Protected operations require role membership and their explicit grant. |
| D20 | Fresh migrations retain 30 inactive/unpriced starter rows and add 58 active/priced workbook rows. | These are migration seed values, not verified current business prices or the contents of a live database. |

Additional current rules: passwords are validated as 8–128 Unicode code points with lowercase, uppercase and digit; new task delivery hours are required at the HTTP create boundary (1–8,760); configured price review does not block payment; and a later refund does not erase an existing linked task.

Sources: [S02–S10], [S13], [S16–S17].

---

# 3. Company details and Arabic presentation

## 3.1 Stored company baseline

| Field | Supplied/seed baseline |
| --- | --- |
| Legal display name | شركة رواد التقدم للدعاية و الإعلان |
| Commercial registration | 1009047542 |
| VAT registration | 312329387200003 |
| Address, preserved as supplied | الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢ |
| Currency | SAR, displayed as ر.س |
| Pricing tax rate | 15%, included in prices in the current calculator |
| Time zone | Asia/Riyadh |
| Interface | Arabic, RTL |

These values are configuration/seed facts from the supplied materials, not independent verification of registration or tax status. A deployed database may contain later authorized settings. Do not silently correct the address spelling or copy unrelated marketing contacts. Use the company-settings interface and approved logo workflow for an authorized correction.

Issued invoice/payment document snapshots preserve their company, buyer, line and template data. Quotations are read-only renderings of the currently saved unpaid order and then-current company configuration. A current-status overlay on a downloaded document is distinct from its retained original. See section 8.

## 3.2 Customer data and Arabic vocabulary

Current create and update requests require a nonblank customer name (up to 200 code points) and a valid ten-digit Saudi mobile matching `05` followed by eight digits. Arabic-Indic/Persian digits are normalized. The same mobile can appear on multiple orders. Historical nullable fields remain readable; the current API does not accept blank new customer data. Company billing adds the structured identifiers/address described in section 6.

| Internal concept | Arabic wording used by the application |
| --- | --- |
| Orders / tasks | الطلبات / المهام |
| Pending / partial / paid / refunded | بانتظار السداد / مدفوع جزئياً / مدفوع / مسترد |
| Created / in progress / completed / failed | جديدة / قيد التنفيذ / مكتملة / فاشلة |
| Quotation | عرض سعر |
| Receipt | إيصال |
| Tax-invoice-style preview | فاتورة ضريبية — a local preview, not evidence of fiscal integration |
| Partial-payment follow-up | متابعة المدفوعات الجزئية |
| Price review | مراجعة الأسعار / مراجعة الطلبات |
| Complaints | الشكاوى |
| Application conditions / mockup | شروط التنفيذ / نموذج المنتج النهائي |
| Sound activation | تفعيل التنبيهات الصوتية |
| System state / backup | حالة النظام / النسخ الاحتياطي |

Keep Arabic text joined and readable, and use LTR isolation for order numbers, phones, UUID-like values and mixed-script technical fragments. Preserve user filenames and entered brands; Arabic-only labels do not require rewriting English file names.

Source locations: `backend/src/main/resources/db/migration/V2__identity_and_settings.sql`, `catalog/CompanySettingsService.java`, `shared/api/OrderCreateRequestDto.java`, `orders/OrderUpdateRequest.java`, `shared/validation/PhoneNormalizer.java`, and frontend Arabic labels/formatters. [S03, S06, S12]

---

# 4. Architecture and technology decisions

## 4.1 Production topology

```text
Authenticated LAN browsers
        | local HTTPS
        v
web: Nginx + compiled React assets
        | same-origin /api/v1 and SSE
        v
app: Spring Boot modular monolith
        |-- PostgreSQL db --> external volume rowad_pgdata
        |-- finalized task AND complaint files --> protected host uploads
        |-- local bounded PDF renderer and retained document snapshots
        |-- host status/command files --> protected Windows maintenance worker

Host-controlled backup/recovery uses a separate maintenance image and restic.
A one-shot db-volume-init service prepares volume ownership.
```

`deployment/compose.yaml` defines the three long-running services and the one-shot initializer. Maintenance Compose/scripts are separate. The database network is internal. The application has no Docker socket; the finite backup command handoff is not arbitrary shell access. PostgreSQL is the shared business authority. No Redis, broker, Kubernetes, object-storage service or external identity provider is introduced.

## 4.2 Declared toolchain, not a latest-version claim

| Layer | Values declared in the uploaded project |
| --- | --- |
| Backend | Java 21; Spring Boot 4.1.1; Spring MVC/Security/Validation/Session JDBC; JDBC/JPA; Flyway. |
| Frontend | React/React DOM 19.3.0; TypeScript 7.0.2; Vite 8.3.0; React Router 8.4.0. |
| Frontend state/forms | TanStack Query 5.103.2; React Hook Form 7.88.0; Zod 4.6.5. |
| Build runtime | Node 24.19.0; npm 11.17.0; project Maven wrapper. |
| Database image | PostgreSQL 17.11 Bookworm, linux/amd64, pinned digest in production Compose. |
| PDF tooling | Playwright Java 1.63.0 with local browser assets; PDFBox 3.0.8; QR-related library code is present. |
| Serving | Built static frontend, local Nginx HTTPS proxy, no production development server. |
| Recovery | PostgreSQL dump plus finalized-file/config manifests and local restic; build script names restic 0.19.1 tooling. |

These are file contents, not independently verified release availability, compatibility, security support or installed host versions. Resolve dependencies and verify the selected toolchain during the release tasks; do not silently substitute floating versions.

## 4.3 Module responsibilities

| Module | Responsibility |
| --- | --- |
| `identity` | Login, sessions, effective grants, manager safety, users/roles and credentials. |
| `catalog` | Item/category reads, catalog maintenance, company settings and approved logo assets. |
| `orders` | Required customer/billing input, authoritative pricing, snapshots, order guards and price reviews. |
| `payments` | Installment allocation/confirmation, one receipt per payment, full refund of a fully paid order. |
| `documents` | Legacy invoices, quotations, installment/final-payment snapshots, local render jobs and status-stamped views. |
| `tasks` and `tasks/files` | Saved order-line eligibility, permanent claims, deadlines, technician transitions and file lifecycle. |
| `complaints` | User submissions, creator access, manager decisions and protected complaint files. |
| `dashboard` / `reporting` | Scoped user metrics and the eight report/export families. |
| `notifications` | Durable domain events, recipient checks, replay, delivery and retention. |
| `operations` / `shared` | Health, storage, maintenance leases, backup status/commands, DTOs and idempotency. |

One database transaction owns each financial command's authoritative mutations. The frontend supplies intent and input; it is not the authority for actor identity, permissions, totals, or successful payment state.

Sources: [S01], module source tree, production Dockerfiles and Compose.

---

# 5. Roles, permissions and authorization

## 5.1 Seeded roles versus effective grants

“Own” means the record creator is the authenticated account. Effective permissions are the union of assigned roles; ordinary ownership and lifecycle guards are not bypassed by adding a role.

| Action | Employee | Cashier | System Manager | Technician |
| --- | --- | --- | --- | --- |
| Create order | Yes | Yes | No | No |
| Read orders | Own | All | All | No |
| Edit/delete eligible order | Own | Own | No | No |
| Legacy invoice issue | Own | All | No | No |
| Print accessible order documents | Own | All | All | No |
| Record full or partial payment | No | Yes | No | No |
| Full refund of fully paid order | No | No | Yes | No |
| Create linked task | Yes | Yes | No | No |
| Read tasks/files | Own | All | All | All |
| Edit/delete CREATED task | Own | Own | No | No |
| Claim CREATED task | No | No | No | Yes |
| Complete/fail | No | No | No | Assigned self |
| Eight reports/export | No | No | Yes | No |
| Users/roles, company/catalog, operations | No | No | Yes | No |
| Price reviews / complaint decisions | No | No | Yes | No |
| Submit complaint / read own complaint | Yes | Yes | Yes | Yes |

This is the default migration matrix, not an immutable licensing scheme. A manager+employee can create their own records; manager+cashier can record payments. A manager alone cannot edit all orders or complete another technician's task. Delegating report, catalog or settings grants is implemented; do not invent a protected-manager requirement for those grant-only services.

## 5.2 Implemented permission catalog

The backend recognizes exactly these 28 capability keys:

```text
orders.create                 orders.read.own              orders.read.all
orders.update.own             orders.delete.own            orders.review
invoices.issue.own            invoices.issue.all
documents.print.own           documents.print.all
payments.confirm              refunds.confirm
tasks.create                  tasks.read.own               tasks.read.all
tasks.update.own              tasks.delete.own             tasks.start
tasks.complete.assigned       tasks.fail.assigned
reports.read                  reports.export
users.manage                  roles.manage
catalog.manage                settings.manage
operations.read               complaints.read
```

Protected-manager membership **and** the corresponding grant are required for refunds, user/role administration, price reviews, complaint-manager access/decisions, and operations status/backup/restore verification. User creation additionally requires the appropriate role-management grant when assigning roles. `catalog.manage`, `settings.manage`, `reports.read`, and `reports.export` use explicit grant checks rather than a universal manager-membership requirement.

A delegated report grant exposes the report capability; it must not be described as automatically limited to the user's own orders merely because that account otherwise has `orders.read.own`. Dashboard metrics, in contrast, explicitly calculate own/all scope from domain read grants. Verify direct API access under custom role combinations.

`orders.update.all`, `orders.delete.all`, task reassignment, reopening, invoice editing and refund reversal are absent capabilities. Adding a permission row/name alone does not implement a capability.

## 5.3 Manager safety and identity lifecycle

The implementation protects the `SYSTEM_MANAGER` role and serializes administrative safety checks under a lock. It prevents removing/deactivating the last usable active manager. **More than one manager account is allowed.** Bootstrap creates an initial manager.

Routine changes are blocked when they would strand an IN_PROGRESS technician without the required execution permissions. There is no hidden manager takeover path. Referenced users are retained/deactivated rather than treated as disposable identities; verify the current reference checks against complaints and review history before release. Roles must be unassigned before ordinary deletion. Permission changes, password resets and disablement revoke sessions.

Current-account activity, authentication version and role grants are checked server-side. Reauthorize reads, document/file downloads, idempotent replays, and exports after permissions change. Hidden buttons alone are not an access boundary.

Sources: [S02], [S09–S11], [S13], [S17].

---

# 6. Order lifecycle, customer data and numbering

## 6.1 Order and buyer input

An order stores UUID, business number, creator, timestamps, optimistic version, required current customer name/mobile, pricing mode/discount, line snapshots, totals, financial state and separate invoice/review metadata. Existing historical rows may have empty optional fields that the current create/update API no longer accepts.

Current `billingType` distinguishes `CUSTOMER` and `COMPANY`. Explicit CUSTOMER input discards company identifiers/address fields; omitted type follows a backward-compatible customer path. COMPANY requires the structured identity and Saudi address validated by `BuyerBilling.normalize`:

| Field | Implemented validation |
| --- | --- |
| Customer/company display name | Required; current customer field limit 200 code points. |
| Mobile | Required, normalized ten-digit `05xxxxxxxx`. |
| VAT identity | `buyerIdType=VAT`; fifteen digits beginning and ending with 3. |
| Alternative identity | One of `TIN, CRN, MOM, MLS, 700, SAG, NAT, GCC, IQA, PAS, OTH`; 1–30 ASCII letters/digits. |
| Street / district / city | Required for company billing; limits 200 / 100 / 100 characters in the normalizer. |
| Building / postal code | Four / five digits. |
| Country | `SA`; defaults to SA if omitted in company normalization. |
| Flattened address | Assembled from the structured fields; maximum 500 code points. |

These are implemented local input rules, not a statement that they satisfy every fiscal requirement. There is no separate customer-account or payment-method module.

## 6.2 Financial state machine

```text
PENDING_PAYMENT --partial amount--> PARTIALLY_PAID --further partial--> PARTIALLY_PAID
PENDING_PAYMENT --full balance-------------------------------------> PAID
PARTIALLY_PAID  --remaining balance--------------------------------> PAID
PAID           --one full refund----------------------------------> REFUNDED
```

Invoice issuance and price-review status are separate metadata, not additional financial statuses. Refunds are available only for PAID, not for PARTIALLY_PAID. Payment confirmation may precede legacy invoice issuance; after any payment, new legacy invoice issuance is rejected by the pending-state guard.

## 6.3 Commercial edit/delete guards

Current commercial editing requires all of: creator identity, corresponding own permission, PENDING_PAYMENT, no issued invoice, no `task_order_line_claim`, and the supplied current version. Deletion also rejects an order with `order_review_event` history. Preserving old task claims after task deletion means a previously linked order is not silently unlocked.

Commercial locks cover customer/billing fields, quantities, price/specification data and totals. Authorized payment/refund state changes, document rendering metadata and price-review decisions remain separate allowed operations. A review decision on a paid/linked order does not reopen commercial content. There is no cancel/void state or ordinary unpaid-issued-invoice correction route.

## 6.4 Business numbers

Order numbers use the PostgreSQL sequence contract: eight zero-padded digits, starting at `00000000`, maximum `99999999`, no cycling. Store/return the display number as a string. Failed/deleted allocations may leave gaps; creation does not use row counts. Invoices and receipts have separate `I-` and `R-` namespaces; tasks use `T-`. A quotation `Q-<orderNumber>` and tax-preview filename `TI-<orderNumber>` are display/file identities, not new fiscal counters.

On recovery, reconcile each number sequence with restored records and any surviving proof of identifiers used after the backup. The original source's ordinary guarded number allocation remains authoritative; an older restored high-water mark is not proof that later numbers were never used.

## 6.5 Manual-price review workflow

A whole-order manual price or configured manual line flags the order for review. `review_status`, `review_version`, reviewer/time/note and `order_review_event` implement a distinct workflow. The manager with `orders.review` can ACCEPT or INVESTIGATE; investigation requires a reason, and the review revision prevents lost concurrent decisions. A duplicate ACCEPT on an already accepted state is rejected. Review history is retained and prevents ordinary deletion.

The code allows financial/task locking and review decisions to coexist. Do not add a payment-blocking approval prerequisite or an edit-all manager power that the implementation does not enforce.

Sources: [S03–S05], [S07], [S10]; migrations V7, V25/V28, V30–V32, V35/V37–V39 and V42.

---

# 7. Prices, dimensions, discounts and VAT calculations

## 7.1 Two implemented pricing paths

The application retains the simple CATALOG/MANUAL calculator and adds a configured-line calculator. These are deliberately documented separately: they do **not** use the same discount-allocation algorithm.

In the simple path, CATALOG uses validated catalog snapshots and permits 0%, 5% or 10% general discount. MANUAL accepts a positive line unit price and requires general discount zero. A raw `unitPriceGross` is not accepted as an unstructured override in CATALOG mode.

When any line has `configuration`, **every line must have configuration**, overall mode must be CATALOG, and the old top-level line `unitPriceGross` must not also be sent. `configuration.manualUnitGross` is the implemented per-line override. Mixed catalog-derived and manually overridden configured lines are therefore supported within one order. The server records manual usage for review.

## 7.2 Configured quantities and priced options

Each configured line supplies integer `itemCount` from 1 to 100,000, optional centimetre dimensions (up to three decimals, positive, maximum 100,000.000), selected catalog option UUIDs, a line discount and optional manual unit gross.

| Catalog unit | Required input | Server quantity |
| --- | --- | --- |
| `المتر الطولي` | Length only; no width | `round(itemCount × lengthCm / 100, 3)` |
| `المتر المربع` | Length and width | `round(itemCount × lengthCm × widthCm / 10000, 3)` |
| Other count/service units | No length/width | `itemCount`, expressed to three decimals |

The submitted `quantity` must exactly equal this computed value. Selection may contain up to three distinct catalog options; options must belong to the selected item and mutually exclusive `group_key` values cannot be chosen together.

Option processing is source-defined: UNIT_REPLACE establishes a replacement unit value; PERCENT modifies that value; UNIT_ADD adds to unit price; ITEM_ADD adds a fixed amount per item count. The configured line's pre-discount gross is `round(unit × quantity + itemAddon × itemCount, 2)`. A manual override replaces the calculated unit and zeroes item add-ons, while selected specifications are still recorded.

For `AA37` / `اكريليك`, V41 adds mutually exclusive 6 mm, 8 mm and 10 mm conditions using +100%, +170% and +200%, equivalent to 2×, 2.7× and 3× the applicable unit value before later add-ons. The seeded base is SAR 600.00; existing saved amounts are not retroactively repriced. Source [S16] contains the exact option IDs and rules.

## 7.3 Discount precedence — preserve the implementation

For configured lines, line and general discounts each permit **0, 5 or 10**. The applied percent is `max(lineDiscountPercent, generalDiscountPercent)`, applied once per line and rounded to cents. They are not added or compounded.

A manual configured line cannot also specify a nonzero **line** discount. However, its **general** discount still applies. Example from `ConfiguredOrderPricingTests`: gross lines 100 with 10% line discount; 100 with no line discount; and manual 80 with zero line discount, under general 5%, produce 90 + 95 + 76 = **261.00**, with total discount **19.00**. This is current code behavior, not a new pricing recommendation. Do not restore the old blanket “manual and every discount are mutually exclusive” rule.

For the simple/non-configured calculator, the order discount is computed on total pre-discount gross and allocated by largest fractional remainder, with line position as tie-breaker. Changing that old path into configured per-line rounding could alter cents; test both explicitly.

## 7.4 Decimal and snapshot rules

Money uses `BigDecimal`/PostgreSQL NUMERIC; money inputs permit at most two decimals and positive unit values up to 1,000,000.00. Quantities permit at most three decimals up to 100,000.000. Current total limit is 100,000,000.00. Use HALF_UP rounding where the source calculator specifies it.

For each final line gross: `net = round(gross / 1.15, 2)` and `vat = gross − net`. Order totals sum line results. Never substitute a separately rounded order-level VAT calculation that changes the saved result. Example: 115.00 × 2 with 10% discount gives gross 207.00, net 180.00 and VAT 27.00. Manual 80.00 without a discount gives net 69.57 and VAT 10.43. These are arithmetic fixtures, not invented sales prices.

The server validates catalog version and saves item/name/unit/base/applied-price/options/dimension snapshots. Refreshing an eligible saved catalog line is explicit. New catalog settings do not rewrite issued financial history. Use the current configured preview endpoint for totals rather than trusting a frontend calculation or supplied actor/total.

Sources: [S04], [S16]; migrations V22–V24, V26–V29 and V41.

---

# 8. Quotation, invoice-preview, issuance, printing and receipts

## 8.1 Current document selection

| Saved order state/action | Implemented document behavior |
| --- | --- |
| PENDING_PAYMENT ordinary print | Read-only quotation from `GET /orders/{id}/quotation/pdf`; no invoice creation or order lock. |
| Non-final installment | A new `receipt` row and immutable `installment-receipt-v1` snapshot with this received amount, cumulative paid value and remaining balance. |
| Final payment / direct full payment | A new receipt-backed `tax-invoice-preview-v3` snapshot whose rendered preview presents the full order. The payment record still contains only the current installment amount. |
| PARTIALLY_PAID ordinary print | Latest retained payment receipt, with earlier receipts available in payment history. |
| PAID ordinary print | Latest receipt-backed full-order tax-invoice-style preview. |
| REFUNDED | Retained payment/document history remains; current status is reflected in the downloaded view. |
| Explicit legacy issue command | One separately numbered retained invoice; still requires pending state and issuer permission. |

The frontend's primary document selector uses the order state and latest receipt ID. A file named `TI-<orderNumber>.pdf` is not a separate regulated invoice identifier and does not prove an invoice-service/fiscal transmission occurred.

## 8.2 Local fiscal boundary

The code contains tax-invoice-style templates, buyer identity/address input and QR-generation code. Those facts do not establish completed legal e-invoicing, signing/onboarding, clearance, reporting or external accounting integration. Describe the output as a **local preview** and retain an external official process until a separately approved and qualified fiscal release exists. Do not add a mandatory fiscal connector to the internal LAN go-live solely because an old KB or template mentions ZATCA.

## 8.3 Quotation and legacy invoice behavior

Quotation rendering reads the saved pending order and checks its version/status again after rendering; it rejects a changed or paid order rather than handing out a stale quote. It does not allocate an invoice number, set `invoice_id`, confirm payment or freeze commercial content.

The retained issue command is different. Under the current authorization, idempotency and order-lock checks, it allocates an `I-` number, stores the immutable snapshot, links the invoice and queues rendering. It does not record payment. If rendering fails, the issued snapshot and commercial lock survive; retry the same document instead of issuing another.

## 8.4 Payment snapshots and reprints

Each payment creates exactly one receipt record with cashier, server time, payment linkage, amounts and order/company/template snapshots. A final installment's record still identifies the final installment; its full-order preview is generated intentionally from the complete order amounts. A snapshot references a legacy invoice only if that invoice existed at payment time; no later backfill changes the original.

Stored snapshot content and cached original PDF/hash are retained. **Downloaded PDF bytes are not universally identical to the stored originals**: `DocumentPdfController` applies `CurrentPaymentStatusPdf.stamp`, and older receipt templates may be rendered through `TaxInvoicePreviewService` before stamping. Current supported installment/full-preview templates use retained PDFs as their base. Verify both the archived original hash and the correctness of derived views.

Printing/download must not record a payment, issue another invoice, allocate a new receipt, alter saved totals, or unlock an order. Browser cancellation and printer failures have no financial effect. Render status/retry are separate authenticated routes for existing documents.

## 8.5 Rendering and printer acceptance

The release bundles the renderer, browser assets, approved local fonts/logos, templates and sounds. Rendering is bounded and local. Test joined/searchable Arabic, RTL/LTR fragments, multipage line tables, totals, clipping, actual paper margins and physical printer output. Reports are distinct expiring artifacts; invoices/receipts remain retained business snapshots.

Sources: [S06], [S18]; `documents/InvoiceService.java`, `documents/CurrentPaymentStatusPdf.java`, `documents/render/`, `payments/ReceiptCreationService.java`.

---

# 9. Installment payment confirmation and full refunds

## 9.1 Payment command

The cashier-capable account records an externally received amount through `POST /api/v1/orders/{id}/payment` with CSRF and an `Idempotency-Key`. With a body, the JSON is `{"amount":"57.50"}`; a body lacking `amount` is invalid. With **no body**, the backward-compatible command pays the entire current remaining balance. This is not the same as submitting an empty JSON object.

The backend locks the order and accepts only PENDING_PAYMENT or PARTIALLY_PAID. It calculates collected totals from all existing payment rows; the requested amount must be greater than zero and no greater than the remaining gross. It inserts the installment, creates a receipt snapshot and render request, and updates order state/version in the command transaction. Non-final payment gives PARTIALLY_PAID; exact completion gives PAID.

## 9.2 Net/VAT allocation

Allocation uses cumulative order proportions, not an independently rounded tax split for each installment. Compute the new cumulative paid gross, round its proportional share of original net to two decimals, then subtract already-paid net. The final payment uses the exact remaining original net. Installment VAT is received gross minus allocated net. Thus the final aggregate reconciles to original net/VAT/gross without cumulative rounding drift.

Example: an order with gross 115.00, net 100.00 and VAT 15.00 may have two installments of gross 57.50, net 50.00 and VAT 7.50. Two payment records and two receipt records are valid; requiring each payment to equal 115.00 is incorrect.

## 9.3 Full refund

Refund requires protected manager membership plus `refunds.confirm`, an idempotency key, and a PAID order. `RefundRepository` sums **all** payment amounts and references the most recent payment by paid time/ID. The one refund records full order/aggregate amounts; it is not restricted to the amount of the linked final installment.

The optional normalized note has a 1,000-character limit. The action records actor/time and changes order state to REFUNDED while retaining all installments and receipts. There is no partial refund, refund from PARTIALLY_PAID, payment unconfirm, refund reversal, or money transfer.

## 9.4 Concurrency, events and recovery boundary

Per-order locking, lifecycle checks, unique constraints and idempotency protect repeated or concurrent commands. The frontend must treat a lost response as ambiguous and retry the same intent with the same key rather than create a second installment. Different intended installments require distinct command keys.

Current `PaymentService` writes `ORDER_PAID` only when the balance is completed; it emits no durable event for a non-final installment. Refund emits `ORDER_REFUNDED`. This is current behavior, not a promised two-second refresh for every installment. Section 16 documents the 15-second follow-up polling.

**Open recovery defect:** production restore validation still compares each installment with the whole order and compares a full refund with each joined payment. Repair the recovery validator to support this implemented model; do not remove partial payments to make old recovery checks pass. [S14]

Sources: [S05], [S06], [S12], [S14], `payments/PaymentController.java`, `payments/RefundService.java`.

---

# 10. Order-linked tasks, ownership and state transitions

## 10.1 New task input and eligibility

A new task through `POST /api/v1/tasks` must include one `orderId`, 1–100 distinct saved `orderLineIds` from that order, and `deliveryHours`. The selected order must belong to the task creator and be PARTIALLY_PAID or PAID. Unpaid/refunded orders, foreign-owned lines and permanently claimed lines are rejected. The availability check is repeated under the order lock, with database trigger protection for linked-line insertions.

The task stores a required title (up to 200 code points), optional description (5,000) and conditions (2,000), creator, number, timestamps/version, technician state, order-line links and delivery deadline. `deliveryHours` is an integer from 1 to 8,760 for current HTTP creation. Deadline derives from task creation time plus the hours; editing hours does not restart the clock from edit time.

Saved order-line identity, quantity, prices and configured specifications are read from the source line. Task users do not enter independent line prices. Technicians receive permitted production details without unauthorized commercial amounts. A subsequent order refund does not erase historical task links.

## 10.2 Permanent claims and line-specific resources

`task_order_line` stores current task links; `task_order_line_claim` retains a permanent claim/tombstone when an eligible CREATED task is deleted. Deleting a task therefore does not make the same order line available for another task or unlock the order. Retrying a failed job requires a genuinely eligible new line/order rather than silently reusing the consumed line.

Current newly linked tasks attach each file and application-option selection to a selected order line. They cannot create unassigned global files/options as a substitute for line resources. At least one DESIGN is required across the task's 1–10 files; there is no implemented “one mandatory design for every selected line” rule. Old unlinked tasks and old global resources have preservation/read compatibility paths; that does not make unlinked HTTP task creation available again.

Application-option labels are snapshotted. Initial options are:

| Code | Arabic label |
| --- | --- |
| CLEAR_ACRYLIC | تطبيق على أكريليك شفاف |
| METAL_BOARD | تطبيق على لوح معدني |
| CUSTOMER_WALL | تطبيق على جدار في موقع العميل |
| VINYL_BOARD | تطبيق على لوح فينيل |
| FOREX | تطبيق على فوركس |
| WHITE_ACRYLIC | تطبيق على أكريليك أبيض |
| BLACK_ACRYLIC | تطبيق على أكريليك أسود |

These production options are separate from catalog price options. Their presence does not recalculate the saved order.

## 10.3 Task state machine and ownership

```text
CREATED -> IN_PROGRESS -> COMPLETED
                      -> FAILED (reason required)
```

Only the creator with the relevant permission may edit/delete a CREATED task. A technician claims atomically; exactly one claimant becomes assignee. Only that assignee with the corresponding execution grant may complete/fail the IN_PROGRESS task. Claim and terminal commands are idempotent. Failure requires meaningful text (up to 2,000 characters under the task validation contract).

After claim, disallowed specification/file edits fail, including edits that began uploading before the claim. There is no implemented direct CREATED-to-terminal action, reassignment, manager takeover, reopening or cancellation state. Multiple concurrent active tasks per technician are permitted.

## 10.4 Views and legacy compatibility

Task queue/detail include own/all read scope, state/creator/technician/date filters, delivery deadline/overdue information and line-specific resources. Legacy saved tasks without order links remain readable and retain supported draft-edit paths; the controller's new-create boundary is stricter than some backward-compatible service constructors. Do not infer public API behavior from a compatibility constructor alone.

Sources: [S07–S08], [S18], `tasks/TaskPolicy.java`, `tasks/TaskExecutionService.java`; migrations V30–V33, V40 and V43.

---

# 11. Attachments and Adobe-format handling

## 11.1 Actual limits and supported formats

`UploadPolicy` sets 20,000,000 bytes per file, 21,000,000 bytes per multipart request, ten task attachments and two active upload streams. Spring configuration uses the same byte limits. A complaint accepts zero to ten optional uploads through the shared finalized-file infrastructure. The old 100 MB limit is superseded throughout this KB.

The bundled allowlist is:

```text
pdf, ai, ait, eps, epsf, psd, psb, tif, tiff, jpg, jpeg, png, gif,
bmp, webp, svg, heic, heif, dng, raw, cr2, cr3, nef, arw, indd,
idml, indt, xd, aep, aepx, aet, prproj, prtl, mogrt, sesx, fla,
xfl, obj, mtl, fbx, stl, mp4, mov, avi, mxf, wav, aif, aiff, mp3
```

Denied extensions include `exe, dll, bat, cmd, ps1, vbs, js, jsx, jsxbin, msi`. ZIP linked-asset support is configurable but **disabled in the supplied policy**; enabled ZIP support is opaque storage, not server extraction. The backend stores native design/project formats; it does not require Adobe applications, edit them, or promise native previews. Current PNG/JPEG thumbnails are separately bounded: 20 million decoded pixels, 512-pixel maximum edge and 2,000,000 output bytes in `ThumbnailService`.

## 11.2 Upload and access flow

Upload one file per request. Temporary uploads belong to the authenticated uploader, use opaque identifiers and safe filenames/storage keys, and are finalized/verified before being consumed by a task or complaint. Current upload access supports authenticated complaint submitters as well as task creators; do not restore the old task-creator-only rule.

The application records file size, classification and SHA-256 and does not expose finalized uploads as an anonymous static directory. Task-file endpoints authorize via parent task; complaint downloads use `GET /complaints/{id}/files/{fileId}` and complaint-specific ownership/manager checks. File UUID knowledge is not permission. Safe download headers, forced attachment disposition for opaque files, traversal protection and type/signature handling remain release-test responsibilities.

## 11.3 Lifecycle and permanent storage

Finalized file bytes reside under the protected mounted upload root, outside container writable layers. The upload state machine, durable metadata, file reconciliation and cleanup queue must keep successful references from pointing at partial files. Replacement uses a new immutable key rather than overwriting a retained blob. Temporary/abandoned uploads and expiring report artifacts are not permanent business attachments.

`FileCleanupWorker` checks both task and complaint references before deleting an orphan. Backup reference enumeration currently does not do so; this is a distinct defect, documented in section 19. Keep cleanup, manifests and restored validation aligned with every durable parent type.

The ten-file cap is per parent, not a limit for the database or the full lifetime of the installation. At 50 tasks/day and two 20,000,000-byte files each, illustrative intake is 2,000,000,000 bytes/day (2 decimal GB), or 60 GB per 30 days before backups. This is a capacity scenario, not a measured forecast or approved deletion policy.

Sources: [S08–S09], [S14], `tasks/files/ThumbnailService.java`, `deployment/nginx/production.conf`.

---

# 12. Screens, interactions, complaints and visual identity

## 12.1 Current frontend routes

| Route | Main function / access |
| --- | --- |
| `/login`, `/change-password` | Local authentication and forced password change. |
| `/`, `/account` | Permission-filtered dashboard, account/password and metric choices. |
| `/orders`, `/orders/new`, `/orders/preview` | Saved orders, new-order/payment-oriented entry, authoritative preview. |
| `/orders/:id`, `/orders/:id/edit` | Detail, payments/history/document actions and eligible creator edits. |
| `/payment-tracking` | Partial-payment follow-up; requires all-order read grant; 15-second refresh. |
| `/order-reviews` | Protected-manager manual-price review; `/orders/reviews` redirects here. |
| `/tasks`, `/tasks/new`, `/tasks/:id`, `/tasks/:id/edit` | Queue, saved-order-line creation, detail and allowed edits. |
| `/complaints` | Submit/read own complaints and authorized manager review/decisions. |
| `/reports`, `/reports/:type` | Eight report families and exports under delegated report grants. |
| `/catalog`, `/admin/company` | Explicit catalog/settings grants. |
| `/admin/users`, `/admin/roles` | Protected-manager administration and grants. |
| `/admin/operations` | Protected-manager sanitized health, backup and isolated restore verification. |

Route guards are not substitutes for server authorization. Lists use server pagination; common list defaults are not universal: complaint controllers default to 20 rows, while other list contracts may use 25. Maximum supported sizes are validated at each endpoint, commonly 100.

## 12.2 Complaint workflow

Every ordinary authenticated account can submit a type, title, body, anonymous-display choice and `uploadIds` list (empty is allowed). Title is required, trimmed and limited to 200; body is required and limited to 5,000. Up to ten distinct uploader-owned verified files may be consumed. The submission service does not use the financial idempotency command wrapper; callers must not assume a replayed submission is automatically deduplicated.

| Type code | Arabic category |
| --- | --- |
| ORDER_SERVICE | الطلبات وخدمة العملاء |
| PRINT_QUALITY | جودة الطباعة أو المنتج |
| DESIGN | التصميم والمواصفات |
| DELAY | تأخر التنفيذ |
| BILLING | الفواتير والأسعار |
| PAYMENT | السداد والاسترداد |
| DELIVERY_INSTALLATION | التسليم والتركيب |
| STAFF_CONDUCT | سلوك الموظفين |
| SYSTEM | النظام أو الملفات |
| OTHER | أخرى |

New complaints start PENDING. The creator can list/read their own submissions and files, including anonymous submissions. A protected manager with `complaints.read` can list/read/decide across complaints. The manager-facing list defaults to PENDING and supports state, type, anonymity, title/body search and creation-date filters.

Manager decisions are ACCEPTED or REJECTED, require a nonblank reply of at most 2,000 characters and the current complaint version, and can resolve a pending complaint only once. Reply, state, actor and time are saved together. Anonymous presentation suppresses creator name in the normal returned view; authenticated identity still exists in the database. Do not promise anonymity from the server administrator, file contents, filenames, or information the submitter places in the complaint.

## 12.3 Arabic presentation and interaction

Use the actual bundled visual assets, RTL components, local typography, dark/light layout surfaces, status labels and accessible form controls. The uploaded earlier KB references `LogoSpecs.pdf` and `RowadPortfolio(1).pdf`; those historical branding assertions were not revalidated from new copies in this update. Runtime logo approval is the implemented PNG/hash/version workflow, not permission to substitute an old portfolio logo or contact data.

Retain actual asset colors and source design tokens; do not present approximate UI colors as independently verified official brand specifications. Logo changes follow company-settings authorization and preserve historical document assets. The documentation package contains no font files.

Confirm irreversible operations, display Arabic validation/conflict messages, keep stale-page errors actionable and clear private cache on logout/account changes. Preserve unsaved form text safely where possible; no fake local success or offline financial command queue is part of this baseline.

Sources: [S09], [S12], [S18], `frontend/src/shared/styles/`, `catalog/ApprovedLogoPolicy.java`, `catalog/BrandAssetService.java`.

---

# 13. Dashboard analytics and report definitions

## 13.1 Report families and authorization

All eight report keys are dispatched by `ReportQueryDispatcher`; an older catalog comment about unavailable report families is not the current dispatcher behavior.

| API type | Main content |
| --- | --- |
| `order-register` | Order/customer/creator/status/document flags, saved totals and filters. |
| `current-financial-position` | Pending and partial balances, collected amounts in nonrefunded orders, refunds and current order value. |
| `payment-refund-activity` | Individual payment/refund events and period collections/outflows. |
| `sales-by-employee` | Creator-attributed order/sales/discount measures. |
| `products-services` | Saved item/unit quantities and allocated values under product filters. |
| `internal-vat` | Internal document/payment/refund tax measures, not a statutory return. |
| `task-overview` | Task state, creator, application options and date-basis measures. |
| `technician-activity` | Claims/outcomes, active work and execution-duration measures. |

`reports.read` and `reports.export` are explicitly delegable grants. The protected manager role is not additionally required by `AuthorizationPolicy` for reports. Export download remains restricted to the requester with current export permission. Do not describe every report as own-scoped automatically: report filters and report grants are separate from ordinary order/task list ownership.

## 13.2 Current financial position — exact installment-aware measures

For the report's filtered order set, let pending gross be the sum for PENDING_PAYMENT, partial gross the sum for PARTIALLY_PAID, partial collected the sum of those orders' payments, and paid gross the sum for PAID.

| Measure | Current source calculation |
| --- | --- |
| `pendingBalance` | pending gross + partial gross − partial collected |
| `currentlyPaid` | paid gross + partial collected |
| `nonRefundedOrderValue` | pending gross + partial gross + paid gross |
| `recordedRefunds` | Sum of matching full refund events |
| `refundedOrderValue` | Gross of orders currently REFUNDED |

Refunded orders do not add to current nonrefunded paid balance. Period gross collections sum installments by their actual payment timestamps, even if later refunded. Period net collections subtract refund outflows occurring in that period. An order paid in September and refunded in October retains September collection and October refund events; the current-state report cannot replace that event-date view.

Rows/totals and exports must avoid multiplying amounts through joins to several payments, lines, options or files. Order-register item filters select matching orders and whole-order totals; product reports calculate matching lines. Task option groups can overlap and must not inflate the distinct task total.

## 13.3 Six user-selected dashboard metrics

The metric catalog has fifteen keys: `ORDERS_TOTAL`, `ORDERS_PENDING`, `ORDERS_PAID`, `ORDERS_REFUNDED`, `ORDERS_THIS_MONTH`, `SALES_THIS_MONTH_COUNT`, `SALES_THIS_MONTH_AMOUNT`, `TASKS_TOTAL`, `TASKS_CREATED`, `TASKS_IN_PROGRESS`, `TASKS_COMPLETED`, `TASKS_FAILED`, `TASKS_DUE_TODAY`, `TASKS_OVERDUE`, `TASKS_COMPLETED_THIS_MONTH`.

The default preference order begins with total orders, pending orders, total tasks, completed tasks, monthly sales count and monthly sales amount, filtered by the current account's available domains. A normal saved selection requires exactly six distinct permitted metrics and an `If-Match` preference version. Reading preferences revalidates them against current permissions and returns up to six available values.

Dashboard order/task aggregates explicitly use own/all read grants. Monthly sales require current PAID state, order creation within the current Riyadh month, and the latest payment timestamp within that month through the current instant. It is a count/full-order-value metric, not a total of every installment received this month. `ORDERS_PENDING` counts only PENDING_PAYMENT, not PARTIALLY_PAID; no separate partial-payment dashboard key is implemented.

## 13.4 Filters, exports and visual acceptance

Report date bases and allowed filters are defined by `ReportRegistry` and period resolution. Riyadh date boundaries are converted to UTC. Current report datasets/snapshots, asynchronous export jobs, bounded local PDF rendering and expiring output must be validated under concurrent business writes. Export all matching data, not only the visible page; the supplied design/tests include multipart PDF/ZIP handling and 24-hour artifact lifetime. Verify the exact supported paths rather than inventing Excel exports or a ledger.

Task wait/elapsed measures remain distinct from financial measures. Existing links do not by themselves create production costing, inventory, profitability or customer-delivery accounting.

Sources: [S11], `reporting/ReportPeriodResolver.java`, `reporting/ReportQueryDispatcher.java`, report/export source files and tests.

---

# 14. Database schema and integrity rules

## 14.1 Persistence and migration authority

The current migration chain is **V1 through V46**. New migration work is required only for an actual implementation change; documentation adoption preserves the existing migration chain.

Spring uses PostgreSQL, Flyway validation/migration, Hibernate `ddl-auto=validate`, no SQL initialization and no automatic Spring Session table creation. Separate administrative, migrator, runtime and backup database identities exist in the deployment design. Runtime application credentials must not become unrestricted recovery credentials.

## 14.2 Main persisted structures

| Area | Current source tables / important relationships |
| --- | --- |
| Identity | `app_user`, `app_role`, `permission`, `user_role`, `role_permission`, session tables, manager bootstrap and throttle/reset support. |
| Company/brand | `company_settings`, `brand_asset`, preserved asset versions/snapshots. |
| Catalog | `catalog_category`, `catalog_item`, `catalog_option`, catalog item/category usage tables. |
| Orders | `sales_order`, `order_line`, structured buyer fields, configured line count/dimensions/options/price flags, review status/revision. |
| Price provenance | `order_review_event` preserves manager price-review decisions and their history. |
| Finance/documents | `invoice`, `order_payment`, `order_refund`, `receipt`, document snapshots/PDF bytes and durable render jobs. |
| Task linkage | `production_task`, `task_order_line`, `task_order_line_claim`, `task_application_option`, `task_line_application_option`, delivery-hours/deadline fields. |
| Files | `file_object`, `temporary_upload`, `task_attachment`, file cleanup queue; task attachments can refer to an order line. |
| Complaints | `complaint`, `complaint_attachment`, versioned pending/accepted/rejected decision/reply fields. |
| Dashboard | `user_dashboard_preference`. |
| Events/jobs | `domain_event`, event dispatch/retention metadata, report jobs and materialized datasets/parts. |
| Operational safety | `maintenance_state`, `idempotency_record`, and supporting worker metadata. |

Large finalized customer files live in mounted filesystem storage; retained invoice/receipt PDF bytes are in PostgreSQL. A database dump therefore does not contain all complaint/task file bytes. Temporary upload/report output is not a substitute for permanent storage.

## 14.3 Implemented financial invariants

The old unique-one-payment-per-order rule is removed by V42. One order can have several payments; each payment retains its own unique receipt. A full refund remains unique per order and references a payment from that order while carrying total aggregate amounts.

PENDING_PAYMENT has no payment/refund. PARTIALLY_PAID has a positive collected aggregate below total and no refund. PAID has collected aggregate equal to order totals and no refund. REFUNDED preserves complete original collection and its full refund. Validate net/VAT/gross at the aggregate and individual receipt-link levels. The old restore script is not an accurate specification of this current schema.

Immutable commercial/document/financial guards are implemented through service transactions and database triggers/constraints. V39 permits review metadata updates on otherwise locked orders without relaxing their commercial locks. Catalog/manual/configured price guards and current status vocabularies must be tested through direct SQL/API boundaries.

## 14.4 Task, complaint and concurrency invariants

Task status/assignee/time/failure fields follow the four-state model. Current task-order linkage is explicit and one-time; claims survive ordinary task deletion. Paid-order eligibility is checked at link insertion. Complaint decisions require a pending state, matching version and reply; the decision becomes immutable through its lifecycle constraints.

Commands use row locks for order finance and technician transitions; edits use expected versions. Database foreign keys, unique constraints and deferred checks are not substitutes for authorization, and UI checks are not substitutes for either.

Domain events are written transactionally for implemented event-producing actions. **Do not claim that every mutation emits a domain event**: non-final payment and complaint workflows do not automatically inherit event/idempotency behavior from other modules. Their observed refresh/retry paths are documented separately.

## 14.5 Recovery invariants

Recovery must preserve the migration version, retained documents/hashes, every finalized reference, installment/refund aggregates, order-line claim tombstones, complaint decisions, role assignments and number high-water marks. Correct the known production count/reference and financial-validator defects; never edit historical rows merely to satisfy an obsolete check. Supported older snapshots require deliberate version-aware validation and upgrade testing.

Sources: migrations V1–V46, [S03–S10], [S13–S17].

---

# 15. API contract

## 15.1 Common conventions

Business routes are under `/api/v1`, with same-origin sessions and CSRF for browser mutations. English identifiers/JSON property names are technical data; user-visible text is Arabic. Money/quantities use exact decimal-string value types, order numbers remain zero-padded strings, and timestamps use UTC/ISO forms.

The implemented idempotency namespaces cover order creation, legacy invoice issue, payment/refund, task creation/start/complete/fail and report export. They do not automatically cover every POST. Complaint creation/decision uses its own service/transaction/version behavior. Ordinary edits use `If-Match`; price-review decisions use `reviewVersion` and complaint decisions carry their version in the request body.

Current business input errors, permissions, missing resources, stale state, oversized files, throttling and unavailable dependencies have structured Arabic error responses. Use actual DTOs/validators and controller status handling rather than old example JSON that omits required customer/task fields. No client-provided actor, financial state, number or total is authoritative.

## 15.2 Explicit controller endpoint inventory

This table contains the 77 explicit `/api/v1` method/path mappings found in current controller annotations. It excludes implicit HEAD/OPTIONS, static assets and Actuator. Handler names are trace pointers, not exhaustive security contracts: guards and lifecycle requirements are described in sections 5–14 and the implementing services.

| Method | Path relative to `/api/v1` | Implemented controller and source line |
| --- | --- | --- |
| POST | `/admin/brand-assets` | `BrandAssetAdminController:27` |
| GET | `/admin/brand-assets/{id}` | `BrandAssetAdminController:38` |
| POST | `/admin/catalog/items` | `CatalogAdminController:24` |
| DELETE | `/admin/catalog/items/{id}` | `CatalogAdminController:38` |
| PUT | `/admin/catalog/items/{id}` | `CatalogAdminController:30` |
| GET | `/admin/company` | `CompanyAdminController:21` |
| PUT | `/admin/company` | `CompanyAdminController:26` |
| GET | `/admin/operations` | `OperationsController:23` |
| POST | `/admin/operations/backup` | `OperationsController:29` |
| POST | `/admin/operations/restore-verify` | `OperationsController:36` |
| GET | `/admin/permissions` | `RoleAdminController:51` |
| GET | `/admin/roles` | `RoleAdminController:26` |
| POST | `/admin/roles` | `RoleAdminController:31` |
| DELETE | `/admin/roles/{id}` | `RoleAdminController:44` |
| PUT | `/admin/roles/{id}` | `RoleAdminController:36` |
| GET | `/admin/users` | `UserAdminController:30` |
| POST | `/admin/users` | `UserAdminController:39` |
| DELETE | `/admin/users/{id}` | `UserAdminController:54` |
| PATCH | `/admin/users/{id}` | `UserAdminController:46` |
| POST | `/admin/users/{id}/reset-password` | `UserAdminController:61` |
| POST | `/auth/change-password` | `AuthController:112` |
| GET | `/auth/csrf` | `AuthController:63` |
| POST | `/auth/login` | `AuthController:69` |
| POST | `/auth/logout` | `AuthController:98` |
| GET | `/auth/me` | `AuthController:106` |
| GET | `/catalog/categories` | `CatalogController:30` |
| GET | `/catalog/items` | `CatalogController:18` |
| GET | `/complaints` | `ComplaintController:51` |
| POST | `/complaints` | `ComplaintController:44` |
| GET | `/complaints/mine` | `ComplaintController:66` |
| GET | `/complaints/types` | `ComplaintController:36` |
| GET | `/complaints/{id}` | `ComplaintController:76` |
| POST | `/complaints/{id}/decision` | `ComplaintController:82` |
| GET | `/complaints/{id}/files/{fileId}` | `ComplaintController:89` |
| GET | `/dashboard` | `DashboardController:20` |
| PUT | `/dashboard/preferences` | `DashboardController:25` |
| GET | `/events` | `EventStreamController:63` |
| GET | `/files/{id}/download` | `FileDownloadController:32` |
| GET | `/files/{id}/thumbnail` | `FileDownloadController:49` |
| GET | `/invoices/{id}/pdf` | `DocumentPdfController:28` |
| GET | `/invoices/{id}/render` | `DocumentRenderController:19` |
| POST | `/invoices/{id}/render-retry` | `DocumentRenderController:24` |
| GET | `/order-reviews` | `OrderReviewController:24` |
| GET | `/order-reviews/{id}` | `OrderReviewController:33` |
| POST | `/order-reviews/{id}/decision` | `OrderReviewController:38` |
| GET | `/orders` | `OrderController:40` |
| POST | `/orders` | `OrderController:73` |
| POST | `/orders/preview` | `OrderPreviewController:18` |
| DELETE | `/orders/{id}` | `OrderController:66` |
| GET | `/orders/{id}` | `OrderController:53` |
| PUT | `/orders/{id}` | `OrderController:58` |
| POST | `/orders/{id}/invoice` | `InvoiceIssueController:22` |
| POST | `/orders/{id}/payment` | `PaymentController:27` |
| GET | `/orders/{id}/quotation/pdf` | `OrderQuotationController:23` |
| POST | `/orders/{id}/refund` | `RefundController:24` |
| GET | `/receipts/{id}/pdf` | `DocumentPdfController:34` |
| GET | `/receipts/{id}/render` | `DocumentRenderController:29` |
| POST | `/receipts/{id}/render-retry` | `DocumentRenderController:34` |
| POST | `/report-jobs` | `ReportJobController:33` |
| GET | `/report-jobs/{id}` | `ReportJobController:43` |
| GET | `/report-jobs/{id}/download` | `ReportJobController:48` |
| GET | `/reports/{type}` | `ReportController:30` |
| GET | `/system/notices` | `SystemNoticeController:34` |
| GET | `/tasks` | `TaskDetailController:48` |
| POST | `/tasks` | `TaskDetailController:79` |
| GET | `/tasks/eligible-orders` | `TaskDetailController:72` |
| GET | `/tasks/options` | `TaskOptionController:19` |
| GET | `/tasks/order-items` | `TaskDetailController:66` |
| DELETE | `/tasks/{id}` | `TaskDetailController:103` |
| GET | `/tasks/{id}` | `TaskDetailController:61` |
| PUT | `/tasks/{id}` | `TaskDetailController:95` |
| POST | `/tasks/{id}/complete` | `TaskDetailController:121` |
| POST | `/tasks/{id}/fail` | `TaskDetailController:132` |
| POST | `/tasks/{id}/start` | `TaskDetailController:110` |
| POST | `/uploads` | `UploadController:43` |
| GET | `/uploads/capacity` | `UploadController:37` |
| DELETE | `/uploads/{id}` | `UploadController:61` |


Publish the existing controller mappings and DTO/service contracts. Regenerate and compare API descriptions with executable services; descriptions remain lower authority than actual route and business guards.

Private `/internal/maintenance` routes expose finite host coordination operations (status, summary, prepare, quiesce, heartbeat, phase, release and recover) under their separate protected local boundary. They are not general LAN business APIs and do not provide arbitrary commands. Keep them blocked at the public proxy.

## 15.3 Current request examples

A configured order uses fetched catalog IDs/versions. The following illustrates one square-metre line; substitute the actual selected UUID/version and omit unsupported fields rather than inventing totals:

```json
{
  "customerName": "عميل تجريبي",
  "customerPhone": "0512345678",
  "billingType": "CUSTOMER",
  "pricingMode": "CATALOG",
  "discountPercent": 5,
  "items": [{
    "catalogItemId": "<selected-catalog-uuid>",
    "catalogVersion": 0,
    "quantity": "2.000",
    "note": "مقاس متفق عليه",
    "configuration": {
      "itemCount": 1,
      "lengthCm": "200.000",
      "widthCm": "100.000",
      "selectedOptionIds": [],
      "discountPercent": 0,
      "manualUnitGross": null
    }
  }]
}
```

`catalogVersion: 0` is an illustrative fetched value, not a value to hard-code. Company billing additionally supplies the fields and identity/address rules in section 6. Catalog dimensions apply only to the selected catalog unit.

A new linked task references a saved eligible order and one of its unclaimed lines:

```json
{
  "title": "طباعة ملصق واجهة",
  "description": "مطابقة التصميم المعتمد",
  "conditions": "مراجعة المقاس قبل التنفيذ",
  "orderId": "<saved-eligible-order-uuid>",
  "orderLineIds": ["<saved-unclaimed-order-line-uuid>"],
  "deliveryHours": 24,
  "applicationOptions": [],
  "lineOptions": [{
    "orderLineId": "<saved-unclaimed-order-line-uuid>",
    "optionCodes": ["CLEAR_ACRYLIC"]
  }],
  "attachments": [{
    "uploadId": "<own-verified-upload-uuid>",
    "retainedFileId": null,
    "kind": "DESIGN",
    "position": 1,
    "orderLineId": "<saved-unclaimed-order-line-uuid>"
  }]
}
```

The eligible order must already have a recorded partial/full payment. No separate task-item quantity/price is submitted. The UUID placeholders are explanatory and must be replaced with real returned values.

Installment request: `{"amount":"57.50"}` with a new idempotency key for a new intended installment. Complaint submission: `{"anonymous":true,"typeCode":"OTHER","title":"عنوان الشكوى","body":"وصف الشكوى","uploadIds":[]}`. Complaint decision: `{"status":"ACCEPTED","reply":"رد المدير","version":0}` using the fetched version.

Sources: actual controller mappings; [S03], [S05], [S07–S09], [S13], [S17–S18].

---

# 16. Live updates and sound notifications

## 16.1 Current event architecture

The backend persists scoped domain events, dispatches them after commit, authorizes recipient/read access, and supports SSE replay/reconnect and retention. The frontend invalidates authorized query families and uses local sounds after browser activation.

New-task, technician outcome, final order-payment and refund notifications are among the implemented event paths. Keep payloads minimal; unauthorized technical users must not receive commercial details merely through SSE. Recheck access after session expiry, role removal, account switch and reconnect.

## 16.2 Partial-payment freshness limitation

`PaymentService.confirmLocked` emits `ORDER_PAID` only when the amount completes the order. Non-final installments return updated paid/remaining totals to the initiating caller but do not write a durable payment-change event. `PaymentTrackingPage` uses `refetchInterval: 15_000` and a manual refresh button. That polling runs as normal page behavior, not only after SSE failure.

Accordingly, this baseline does not promise a two-second cross-session update for every installment or instant dashboard/report refresh from a missing event. Test and document the actual query refresh behavior. Adding an event for every installment and expanding query invalidation is an **optional functional improvement requiring explicit scope**, not an automatic go-live blocker inherited from the old KB's two-second wording.

## 16.3 Reconnection and sounds

The SSE design includes ready/high-water metadata, replay cursors, replay-gap handling, heartbeat and bounded reconnect. The application uses seven-day event retention as an operational delivery queue. Sound activation/test controls and visible fallback remain necessary; a closed, suspended, muted or unauthenticated browser is outside audible notification delivery.

Test replay deduplication, no burst of old sounds, query refresh after gaps, Nginx streaming behavior and current authorization. Background event/poll traffic must not silently extend the human-idle session. No external push service, email or WhatsApp delivery is implemented.

Sources: [S05], [S12], [S17], `notifications/EventStreamController.java`, event/replay/retention services and frontend event/sound modules.

---

# 17. Security and offline behavior

## 17.1 Authentication and sessions

Authentication is local, server-session based, with Spring Session JDBC and no bearer token stored in browser localStorage. Current password validation allows 8–128 Unicode code points with lowercase, uppercase and digit; symbols are optional. BCrypt cost is 12. Verify the actual encoder/input-length and multibyte behavior in runtime tests rather than assuming a validator's limit proves successful hashing for every input.

Bootstrap/temporary credentials require first-use change and a controlled local handoff. Account/role/password changes invalidate affected sessions. Session policy enforces 60 minutes of human inactivity and a 12-hour absolute lifetime; designated background calls do not renew human activity. Production cookies are Secure, HttpOnly and SameSite=Lax. Login/mutations must be tested with the actual CSRF flow, not by disabling it.

## 17.2 Authorization and privacy

Current active account/auth-version/grants are resolved server-side. Protect own/all record access, task/complaint parent-file access, documents, exports and operations commands. Protected manager checks are capability-specific; multiple managers are permitted.

Retain existing financial actor/time fields and price-review history. Logs must not expose credentials, cookies, request bodies, complaint content, uploaded bytes or unnecessary customer data. Anonymous complaint display has the boundary stated in section 12, not administrator-proof anonymity.

## 17.3 Container, proxy and host boundaries

Production Compose uses nonroot service users, read-only roots, reduced capabilities, resource/process limits, explicit writable mounts and private database networking. The volume initializer is a limited one-shot exception for ownership setup. Only the HTTPS proxy is published to the intended LAN; the application management endpoint is loopback-bound. Protected host files provide configuration and maintenance credentials.

Keep proxy forwarding/trust, login throttling, CSP/safe text, upload safety and local renderer network restrictions qualified against the exact production path. No Docker socket is mounted into the application. Backup requests use a finite host command protocol rather than permission to run arbitrary scripts.

## 17.4 WAN-independent business operation

The production bundle must already contain the app/frontend, database/web/maintenance images, Java runtime, templates, approved assets, local fonts/sounds, browser renderer and backup tools. Production Compose uses `pull_policy: never`; startup is not a dependency-download/build workflow. Toolchain provisioning and updates occur separately on a controlled build machine.

With WAN disconnected and LAN intact, verify authentication, orders, installments, tasks, complaints, uploads/downloads, documents, reports and backup operation. If the local host/LAN fails, business mutations cannot succeed. Preserve safe unsaved form work, expose uncertainty and retry idempotent actions correctly; do not introduce a deferred offline payment queue.

Sources: [S01–S03], [S08–S09], [S13], [S17], security/proxy/renderer source configuration.

---

# 18. Host deployment and resource budget

## 18.1 Target, not a verified installation

The supplied documents target a Windows/Docker Desktop host, historically an iMac17,1 with a 3.3 GHz quad-core i5 and 24 GB RAM. This update does not inspect the real PC, its current OS servicing status, virtualization, storage or installed Docker version. Record the actual machine and verify current vendor support/licensing during deployment. Do not treat the old target or an archived screenshot as current production qualification, and do not silently move the application to cloud.

## 18.2 Configuration encoded in the source

| Item | Current source value/behavior |
| --- | --- |
| Compose project | `rowad` |
| Services | `db`, `app`, `web`; one-shot `db-volume-init`; separate maintenance tooling. |
| App profile | Explicit `prod` in production Compose; base Spring default is `dev`, so do not omit the production profile. |
| Image platform / pulling | Linux amd64; pinned digests/approved variables; `pull_policy: never`. |
| Memory limits | db 768 MiB; app 1,792 MiB; web 128 MiB; initializer 64 MiB. |
| Database | `max_connections=40`, `shared_buffers=128MB`, `work_mem=2MB`, `maintenance_work_mem=64MB`. |
| Application pool | Maximum 10 connections. |
| Durability switches | `fsync=on`, `synchronous_commit=on`, `full_page_writes=on`. |
| Logging | Compose json-file rotation, 10 MB × 3 files per configured service. |
| LAN entry point | Host-configured HTTPS 443 → web 8443; setup/start guards currently expect 192.168.1.3. |
| Setup capacity guard | Current installer requires at least 245 GiB free according to its configured validation. |

These limits do not prove actual total Windows/WSL/Docker memory or CPU use. The old 4 GB WSL cap/two processors/1 GB swap proposal and “20%” budget are tuning references, not code-installed host settings or guaranteed performance. Measure the actual shared workstation, including renderer and backup peaks.

## 18.3 Protected storage and configuration

| Resource | Intended installed placement |
| --- | --- |
| PostgreSQL | External Docker volume `rowad_pgdata` at `/var/lib/postgresql/data`. |
| Finalized files | Protected host upload directory, normally `C:\RowadData\uploads`. |
| Report temporary output | Separate protected report-temp directory. |
| Runtime/setup config | Protected `C:\RowadData\config` and approved config-file paths. |
| Secrets / TLS | Protected `C:\RowadData\secrets`; distribute public trust material, not signing keys. |
| Release bundle | `C:\RowadApp\releases\<version>` or the approved installed path. |
| Status / backup command handoff | Dedicated protected host directories mounted with the required read/write permissions. |
| Backup repository/staging | Verified local Desktop repository and separate protected staging; reconcile template path differences. |

Resolve the actual hosting account's Desktop, verify it is not cloud-redirected, and use one consistent configured repository path. Merely naming two folders differently does not make them independent physical failure domains.

## 18.4 Startup, access and installation boundaries

The root `Start-Rowad.ps1` targets development (`rowad-dev`, development Compose/cache/build paths). **It is not the production launcher.** Use the installed `deployment/scripts/start.ps1 -ConfigPath <protected-config>` after the guarded setup workflow. Normal production startup checks expected storage; missing live storage must not silently initialize an empty business database.

Cold boot, Docker engine availability, account sign-in, locked session, logoff, scheduled task and power recovery need actual host tests. A container restart policy does not itself start a stopped/unavailable Docker engine. Keep service uptime and screen lock separate, and do not enable insecure host auto-logon as an undocumented shortcut.

Sources: [S01], [S15], `deployment/templates/`, production setup/start/TLS/firewall scripts. Current external platform support is a deployment verification task, not a claim established by this source-only update.

---

# 19. Persistence, daily backup and recovery

## 19.1 What is already persistent

Production Compose mounts the external named volume `rowad_pgdata` at PostgreSQL's data directory. Finalized task and complaint files are mounted from the protected host upload path. Document snapshots and original invoice/receipt PDFs are stored in the database. Recreating application containers is not a fresh business installation when these same stores are retained.

“Permanent database” means persistent across intended container recreation/startup with tested recovery, not immunity to manual volume removal, Docker reset, disk failure, theft, malware or loss of recovery credentials. Keep the existing database durability switches enabled. A source declaration of a volume does not prove the actual operating PC is using it.

## 19.2 Implemented backup/restore architecture and defects

The host workflow uses a PostgreSQL dump, restic, file/reference manifests, protected configuration, offline image identity and maintenance coordination. The app exposes finite BACKUP and RESTORE_VERIFY requests. Manager Restore verifies an isolated destination; it is not an in-place live database replacement.

**Two confirmed source defects remain:**

| ID | Current problem | Required correction without changing business scope |
| --- | --- | --- |
| F01 | `maintenance-entrypoint.sh` reference/count SQL enumerates `task_attachment` only; include-list/manifests/restore counts share that assumption. Complaint-only file bytes can be omitted while their DB rows survive. | Include every durable file parent, including `complaint_attachment`, in enumeration, snapshot inclusion and independent restored validation. Add a complaint-only attachment recovery test. |
| F02 | `Restore-Host.ps1` checks each payment against full order totals and full refund against each joined payment. Valid V42 installments/refunds are rejected. | Validate collected aggregates, remaining balance/status, individual receipt linkage and the full refund's aggregate with its designated payment link. |

The corrected complete-recovery model is a **required fix**, not functionality already proven. Do not describe current backup success as assurance of complete complaint-file recovery. Do not remove installment functionality or relax integrity checks to satisfy old validators.

A further qualification issue is that the full restore-drill wrapper expects at least one file and two document hashes; separate representative rehearsal prerequisites from legitimate empty-installation recovery. An initial production backup must not require fake business transactions to meet fixed sample counts.

## 19.3 Scheduling, content and retention

The existing default schedule is daily 03:00 Riyadh under the tested host account, with missed-run/retry/status handling to be qualified. Proposed/default retention is 14 daily, eight weekly and twelve monthly points, preserving the implemented latest production recovery points. Repository initialization/password handling, scheduled-account permissions, Docker availability and actual task registration remain installation work.

An actual backup invocation needs the snapshot mode, such as `backup.ps1 -ConfigPath <backup-run-config> -SnapshotOnce`; `-ConfigPath` alone is preflight, not a completed snapshot. Coordinate the dump and finalized-file/config capture with the maintenance lease and worker drain. Failed scans/processes/verifiers must preserve the previous good point and report failure.

A complete recovery set needs the database dump (including document originals), all referenced finalized task/complaint bytes, verified manifest/schema/image identities, required protected configuration and independently recoverable credentials. Temporary uploads, regenerable reports and caches are not permanent business records. The recovery password must not exist only inside the encrypted repository it unlocks.

## 19.4 Same-PC boundary and recovery objectives

The requested baseline includes a non-cloud backup repository on the same PC. That can support logical/container recovery while its storage survives; it cannot establish recovery from loss of the whole PC or the same physical disk. **A separate physical/offline copy is recommended, not silently added as an already approved mandatory dependency.** Record the owner's accepted failure boundary; add the extra destination only when approved.

Daily snapshots expose changes since the last verified cutoff; a failed or missed run extends that interval. Display actual backup age and restore-verification status. The old two-hour recovery objective is a rehearsal target, not a measured result. Source drill thresholds and host performance must be reviewed explicitly before they become release acceptance obligations.

## 19.5 Isolated restore and controlled live cutover

Select and verify a known snapshot, restore into new protected directories and a new test volume, use matching offline image/schema identities, validate all references/hashes/counts and business invariants, then test the restored application. Include creator/manager access, installments/refunds, task claims/deadlines, complaint-only attachments, documents, reports and number sequences.

Keep live data untouched during ordinary RESTORE_VERIFY. A real live recovery is a separately controlled host procedure: close access/writes, preserve surviving prior state, validate the candidate, reconcile identifiers, approve cutover, check readiness/business behavior and reopen only when safe. On failed verification keep the live system or preserved state intact.

## 19.6 Storage growth and maintenance

Forecast database PDFs, real design-file sizes, staged dumps, restic retention, temporary work and the Docker/WSL disk image together. Observe the actual partition containing the backup repository; stale or missing host measurements are not healthy readings from another drive. Do not delete referenced production files automatically merely to clear capacity. Test low-space admission and reserve behavior on the actual relevant volumes.

Sources: [S01], [S08–S09], [S13–S15], `deployment/scripts/Backup-ResticStage.ps1`, repository/scheduler/retention/restore scripts.

---

# 20. Nonfunctional verification and acceptance targets

This table retains NFR01–NFR15 for traceability, but separates source behavior from qualification. **No target in this table is a claim of a passed production test.** The inherited workload and latency numbers are proposed qualification benchmarks to confirm for the real host; they are not authority to remove implemented features or require absent KB-only features. Data integrity, access control and recovery defects must still be corrected independently of latency decisions.

| ID | Current baseline and qualification requirement |
| --- | --- |
| NFR01 | Verify Arabic custom UI, messages, labels and business documents, RTL layout and mixed-direction identifiers. Native browser/printer dialogs are outside application localization. |
| NFR02 | Qualify the implemented business workflow with WAN disconnected and LAN available, including local PDF generation and host backup execution. |
| NFR03 | Retain ten simultaneous users, 36,500 orders and 18,250 tasks as representative test inputs; include multiple installments, complaints and realistic design files. These are planning quantities, not measured limits. |
| NFR04 | Confirm a host-specific latency gate before testing. Inherited proposed benchmarks are list/detail p95 below one second and ordinary mutation p95 below two seconds, excluding transfers/render jobs. Record measured results and reviewed exceptions. |
| NFR05 | Qualify event delivery/replay for events the code actually emits. The inherited two-second event benchmark does not apply to non-final installments, which currently rely on a 15-second tracking poll. Faster installment events are optional scope, not a missing mandatory feature. |
| NFR06 | Verify the implemented 20,000,000-byte file limit: success at the boundary, clean rejection at 20,000,001 bytes, and bounded streaming/concurrency. This replaces every old 100 MB test. |
| NFR07 | Retain a small-document generation benchmark below ten seconds as a proposed measured-host gate. Verify one bounded renderer, job progress, failure handling and large report export rather than asserting a guaranteed time. |
| NFR08 | Prove issued/non-pending/task-linked commercial order locks, claimed-task content locks, immutable financial records, and separately permitted order-review metadata changes. |
| NFR09 | Prove duplicate-safe keyed financial/claim/issue operations and database concurrency constraints. Multiple distinct legitimate installments are allowed; do not test “one payment per order” as the invariant. |
| NFR10 | Recreate containers and reboot with the same production stores; verify persistence. Test destructive loss/recovery only on disposable storage, never the sole live copy. |
| NFR11 | Correct F01/F02, then prove coherent DB plus all task/complaint file recovery, valid financial totals and application behavior. A backup process exit or nonempty archive is not complete recovery proof. |
| NFR12 | Measure the actual Windows/WSL/Docker, application, database, renderer and backup load together. Resource ceilings are configuration, not a guarantee of 20-percent total host use. |
| NFR13 | Inspect Arabic PDF shaping, searchable text, number direction, multi-page tables, status-stamped downloads and actual printer output. Distinguish archived originals from derived download bytes. |
| NFR14 | Verify current permissions, parent-object file/document/report authorization, protected manager checks, private maintenance control and no unintended LAN database/backend exposure. |
| NFR15 | Show actual backup freshness and unknown/stale operational state honestly. Document same-PC loss boundaries and obtain explicit approval for any additional backup destination. |

Sources: source groups cited in sections 4–19; workload/initial benchmark provenance is the supplied historical KB. Test selection and evidence belong to sections 21 and 24 and the updated ToDo list.

---

# 21. Acceptance tests

All cases below are **NOT RUN in this document-reconciliation pass**. They are current-behavior acceptance definitions, not carried-forward historical PASS results. AT01–AT50 retain their identifiers; AT51–AT68 cover implemented later behavior and recovery regressions. Optional section 26 does not add requirements to current acceptance.

## 21.1 Orders, documents and financial records

| ID | Required test outcome |
| --- | --- |
| AT01 | Create first order on clean install: number is exactly 00000000 and status is بانتظار السداد. |
| AT02 | Create orders concurrently: every committed number is unique; deleted/failed allocations are not reused. |
| AT03 | Reach configured sequence maximum in a test database: the next create fails in Arabic, existing data remains available. |
| AT04 | Create/update rejects blank customer name or mobile; valid normalized Saudi ten-digit mobile succeeds. Historical nullable customer records remain readable without weakening new-input validation. |
| AT05 | Multiple catalog lines and decimal quantities produce server-calculated totals. |
| AT06 | 115 × 2 with 10% discount gives 207 total, 180 net, 27 VAT; frontend/PDF/report match. |
| AT07 | Accept only 0/5/10 discounts. Reject 20 or 7. Whole-order MANUAL requires zero general discount; configured manual lines require zero line discount but still receive the general discount. |
| AT08 | Exercise rounding-cent allocation across many lines; allocated discounts and VAT totals reconcile exactly. |
| AT09 | Creator can edit/delete only eligible pending, unissued, unclaimed orders with current version. Other users cannot edit them. Existing order-review history additionally prevents deletion. |
| AT10 | Exercise the retained legacy unpaid invoice-issuance API: content locks, financial status stays pending, and ordinary printing remains distinct from issuance. |
| AT11 | Record a direct full payment before legacy issuance: one payment and receipt record exist, the full-order tax-preview template is selected, commercial content locks, and later legacy issuance fails. |
| AT12 | Repeated quotation/receipt/invoice downloads and cancelled prints do not change financial records or document numbers. Compare archived originals separately from status-stamped or legacy-derived downloads. |
| AT13 | Repeated keyed legacy issuance creates one invoice. Renderer failure keeps the snapshot/lock and retries the same document rather than allocating another. |
| AT14 | Repeating the same keyed payment does not duplicate it. Different valid installment commands create separate payment/receipt records up to the remaining order balance; concurrent overpayment is rejected. |
| AT15 | Non-manager refund attempt fails, even when calling the endpoint directly. |
| AT16 | Manager full refund preserves all records; current paid amount becomes zero; repeat refund fails/no-ops safely. |
| AT17 | September payment and October refund preserve +115 and −115 in their respective period reports. |
| AT18 | Catalog/company/brand changes do not rewrite saved commercial snapshots or archived issued-document originals. Test the separate current-status and legacy-preview download behavior explicitly. |
| AT19 | Refunded order cannot be edited, deleted, paid again or newly invoiced when no original invoice existed. |

## 21.2 Task ownership and authorization

| ID | Required test outcome |
| --- | --- |
| AT20 | Public task creation requires one creator-owned PARTIALLY_PAID or PAID order, nonempty saved/unclaimed line IDs and deliveryHours. Reject unpaid/refunded, foreign, mixed-order, unsaved and previously claimed lines; retain historical unlinked task reads. |
| AT21 | Save supported production application options against selected task order lines, preserving labels and legacy resource reads. Do not confuse them with priced catalog options. |
| AT22 | A task has 1–10 total attachments and at least one DESIGN across the task; MOCKUP is optional. Linked-task attachments identify selected order lines. Do not impose one DESIGN per selected line. |
| AT23 | Owner can edit/delete Created task; another creator cannot. Cashier can read every task. |
| AT24 | Two technicians claim concurrently: one succeeds; the loser receives an Arabic conflict. |
| AT25 | Once claimed, creator cannot edit/delete/add/remove attachments via UI or direct API. |
| AT26 | Only assigned technician can complete/fail; another technician and manager alone cannot. |
| AT27 | Blank failure reason is rejected; nonblank reason persists and task becomes terminal Failed. |
| AT28 | No reverse/reopen/reassign/Created-to-completed transition exists. |
| AT29 | Combined-role grants remain subject to owner/state/parent-object checks. Multiple protected managers are allowed; membership does not confer an edit-all or technician-takeover capability. |
| AT30 | A technician without additional order/report grants cannot read commercial order data. Separately test deliberately delegated reports.read/export; report grants are not automatically restricted to ordinary own-order visibility. |
| AT31 | Concurrent administrative changes cannot remove the last active usable manager. Two or more valid manager accounts are allowed. |
| AT32 | Password reset, deactivation and role removal revoke sessions; referenced identities/items retain historical attribution. |

## 21.3 Files, reports, offline behavior and resilience

| ID | Required test outcome |
| --- | --- |
| AT33 | Upload needed Adobe/design sample formats at or below 20,000,000 bytes; authorized downloads match original file hashes. Test the configured allowlist rather than claiming native Adobe rendering. |
| AT34 | Oversized, traversal, disguised executable and forbidden active-content upload attempts are rejected safely. |
| AT35 | Interrupted upload never appears as a valid design; abandoned staging file is eventually cleaned. |
| AT36 | Unauthorized user cannot download a guessed file/document/report UUID. |
| AT37 | Each implemented report family exports its full filtered result, not just the page. Verify PDF/part-ZIP output and delegated report permissions; do not invent an XLSX export. |
| AT38 | Report snapshot remains internally consistent while other users confirm/refund orders. |
| AT39 | Multiple installments, order lines, task links and application options do not multiply distinct counts or monetary totals in reports and dashboards. |
| AT40 | All custom English UI/error/default component labels are absent; RTL, Arabic font and PDF layout pass manual inspection. |
| AT41 | Activate sound, create task from another PC: sound plays once; reconnect does not replay a burst of old sounds. |
| AT42 | With WAN disconnected, exercise login, quotation, installments/full payment, refund, eligible task workflow, complaints, reports/PDF and actual host snapshot creation. |
| AT43 | Stop backend or disconnect LAN: writes report failure/pending uncertainty correctly, never false success; retries are idempotent. |
| AT44 | Restart containers with intact storage: committed records and files remain. |
| AT45 | On disposable destinations, restore the Desktop snapshot to a new DB volume. Verify corrected installment/refund invariants, task/complaint files, original documents, permissions and number allocation. |
| AT46 | Interrupt backup: previous good backup remains usable; failed run is not marked successful; maintenance recovers safely. |
| AT47 | Simulate low disk space: reject new uploads before reserve exhaustion and show Arabic warning without deleting business records. |
| AT48 | Cold-reboot host and follow the documented login/engine-start procedure; measure downtime rather than assuming automatic recovery. |
| AT49 | Run the agreed ten-user representative dataset on the actual host and record ordinary-request, PDF, backup and total host resource measurements. Distinguish proposed benchmarks from measured passes. |
| AT50 | Controlled crash tests on disposable data must not leave invalid installment/refund/claim state or referenced partial files; distinguish a legitimate partial-payment state from a partially committed transaction. |

## 21.4 Current implementation extensions and recovery regressions

| ID | Required test outcome |
| --- | --- |
| AT51 | Verify CUSTOMER versus COMPANY buyer fields, required company billing inputs where applicable, and preservation of historical buyer/company snapshots. |
| AT52 | Verify count and centimetre dimensions against linear/square-metre quantity formulas, precision limits and submitted-quantity equality; reject invalid combinations. |
| AT53 | Verify configured option ownership, maximum three selected options, exclusive groups, option calculation order and manual override behavior. |
| AT54 | Verify configured max(line discount, general discount) once per line. The source test fixture 100 at 10%, 100 at 0%, manual 80 at 0%, with general 5%, totals 261.00, not a stacked-discount value. |
| AT55 | Verify AA37 acrylic thickness options against V41: 6 mm 2×, 8 mm 2.7× and 10 mm 3× base unit price; selection is mutually exclusive. |
| AT56 | Verify tiny installments, final balancing installment, aggregate net/VAT/gross, remaining balance, paid timestamps and designated refund payment linkage. |
| AT57 | Verify unpaid quotation, partial installment receipt and final full-order preview selection. Preserve each installment record and immutable original snapshot while checking derived PDF status marks. |
| AT58 | Verify deliveryHours limits/deadline calculation, line-level resources, concurrent line claims and permanent task-line tombstones after eligible task deletion. |
| AT59 | Verify manager price-review ACCEPT/INVESTIGATE, required investigation reason, separate reviewVersion/history and no reopening of commercial locks or new payment prerequisite. |
| AT60 | Verify authenticated complaint creation, creator-own list, protected manager review, category/status/search/date filters, pending default and allowed attachment limits. |
| AT61 | Verify anonymous complaint display and its limits: stored submitter identity remains; metadata, files, free text and privileged host access must not be misrepresented as anonymous. |
| AT62 | Verify one complaint ACCEPTED/REJECTED decision with nonblank reply and current version; reject repeated/stale decisions and test direct attachment authorization. |
| AT63 | Back up a complaint-only file, restore to a new destination and download via the authorized complaint API; compare SHA-256. A task-only recovery fixture cannot satisfy this test. |
| AT64 | Verify exactly six distinct configured dashboard choices from the permitted catalog, own/all scoping, permission-change revalidation and monthly sales using final-payment time without installment duplication. |
| AT65 | Verify non-final payment behavior honestly: the payer gets its response and payment tracking polls every 15 seconds; final ORDER_PAID uses the existing event path. Do not claim a non-final event exists. |
| AT66 | Verify manager BACKUP and RESTORE_VERIFY requests and host processing; ordinary Restore leaves live data in place. |
| AT67 | Verify valid empty/new-installation recovery without artificial orders, files or documents, separately from a representative rich-data restore drill. |
| AT68 | Verify production start points at the installed production script, retains rowad_pgdata and required host paths, refuses missing expected storage and does not start the root development stack. |

Never execute destructive storage or power-loss tests against the sole production copy. Retained test text is a target definition; where a test assumes a capability, resolve it against the actual endpoint/service and the current scope before approving a result.

---

# 22. Release work and repository structure

## 22.1 Existing implementation, not a new build specification

The supplied archive contains a developed application, not only a proposal. Current inventory: 310 main Java source files, 103 Java test files, 123 frontend TypeScript/TSX source files, 46 migrations, 43 deployment PowerShell scripts and 50 browser specification files. These are file counts, not coverage percentages or passing-test counts.

The source archive has nested component ZIPs. Expand each into its matching directory before working with the repository: `backend.zip` → `backend/`, `frontend.zip` → `frontend/`, `tests.zip` → `tests/`, `tests/e2e.zip` → `tests/e2e/`, and `release.zip` → `release/`. Do not flatten different component `src` directories together or treat bundled generated output as a fresh successful build.

```text
rowad/
  docs/                         KB, decisions, API descriptions, release evidence
  backend/
    src/main/java/com/rowad/     identity, catalog, orders, payments, documents,
                                tasks, complaints, dashboard, reporting,
                                notifications, operations, shared
    src/main/resources/         application config, upload policy, assets/templates
      db/migration/             V1 through V46
    src/test/                   unit and integration specifications
  frontend/
    src/app/                    router, session, application shell
    src/features/               order/payment/task/complaint/report/admin screens
    src/shared/                 UI, API/events, formatting and assets
    tests/                      frontend tests
  deployment/
    compose.yaml                production topology and persistence
    scripts/                    guarded setup/start/build/backup/restore/update
    nginx/                      production proxy and TLS settings
    templates/                  deployment configuration examples
  tests/
    e2e/                        browser scenarios
    release/                    release/script checks
    load/                       performance scenarios
  release/                      offline bundle manifests and packaging materials
  Start-Rowad.ps1                development-only convenience launcher
```

## 22.2 Current path to release

Preserve a reproducible source snapshot. Correct the confirmed recovery defects and incompatible validation; align documentation/API descriptions to code; qualify schema, permissions, money, linked tasks, complaints and document behavior; build a fresh manifest-bound offline release; then qualify the real Windows host, LAN, persistence and unattended recovery workflow. The companion 206-instruction ToDo list supplies the detailed order and evidence gates.

Build using the declared project toolchain and lockfiles, or change them deliberately and retest. The source declares Java 21, Node 24.19.0, npm 11.17.0 and PostgreSQL 17.11; declaration is not independent verification of package availability or current platform support. Validate the actual build inputs and image digests. CI must provision the PostgreSQL binaries it currently expects through `PGBIN`.

The version-frozen KB checksum in `deployment/scripts/build.ps1` does not match the archive's KB. After adopting this updated KB, refresh that expected checksum through a reviewed baseline change, then test the guard. **This documentation delivery does not modify the script, runtime source, migrations or installed system.** Do not remove the checksum gate to hide a mismatch.

## 22.3 Evidence limits

This revision reconciles source/configuration and document claims. It does not execute or certify the complete backend/frontend/browser suite, actual Docker Desktop deployment, Windows PowerShell host scripts, printers, ten-user performance or disaster recovery. Older `dist`, reports, screenshots and PASS entries are historical artifacts, not qualification of a newly packaged release. Keep new results explicitly NOT RUN until executed, and record failures separately from missing test-environment dependencies.

Sources: [S01], [S14–S18], source archive inventory and the actual repository paths.

---

# 23. Current catalog seeds and commercial configuration

## 23.1 Seed data versus actual production configuration

The initial V11 migration contains 30 historical starter products/services with no price and inactive status. V22 adds a distinct workbook-sourced catalog of **58 active priced records, AA01–AA58**, with categories, descriptions/material fields, units, warranty and estimated-production-hour metadata. Later migrations add pricing options, including V41 acrylic thickness choices. A fresh full migration chain therefore differs materially from the old “everything is inactive and unpriced” statement.

The table below transcribes V22 seed values, not a live database export, a new selling-price recommendation or confirmation that the owner has approved them for launch. Managers can change current catalog data, so inspect the actual production database before using a seed value commercially. Existing order-line snapshots retain historical applied values.

## 23.2 Workbook-sourced seeded records

Prices are stored VAT-inclusive SAR unit prices; production-hour values are source metadata, not a promised delivery SLA. Preserve the exact source units when applying the configured quantity formulas in section 7.

| Code | Arabic catalog name | Unit | Seed price (SAR, VAT-inclusive) | Production hours |
| --- | --- | --- | --- | --- |
| AA01 | ستكر | المتر المربع | 70.00 | 24 |
| AA02 | بنر | المتر المربع | 70.00 | 24 |
| AA03 | كانفس | المتر المربع | 100.00 | 24 |
| AA04 | ملابس | القطعة | 35.00 | 24 |
| AA05 | ملابس DTF | القطعة | 50.00 | 24 |
| AA06 | ختم | القطعة | 90.00 | 24 |
| AA07 | ستكر مثقب | المتر المربع | 100.00 | 24 |
| AA08 | فلم أبيض | المتر المربع | 100.00 | 24 |
| AA09 | طاقية | القطعة | 25.00 | 24 |
| AA10 | اكواب | القطعة | 25.00 | 24 |
| AA11 | ميدالية | القطعة | 50.00 | 24 |
| AA12 | وشاح | القطعة | 40.00 | 24 |
| AA13 | أكياس | القطعة | 30.00 | 24 |
| AA14 | بطاقات بلاستيك | القطعة | 30.00 | 24 |
| AA15 | مجلد مدرسي | القطعة | 60.00 | 24 |
| AA16 | رول أب | القطعة | 180.00 | 24 |
| AA17 | تغليف فاخر | القطعة | 80.00 | 24 |
| AA18 | لوحة فلين | المتر المربع | 120.00 | 24 |
| AA19 | لوحة كريليك | المتر المربع | 450.00 | 24 |
| AA20 | لوحة كانفس | المتر المربع | 100.00 | 24 |
| AA21 | لوحة فوركس | المتر المربع | 140.00 | 24 |
| AA22 | لوحة بنر | المتر المربع | 140.00 | 24 |
| AA23 | بروش اكريليك | القطعة | 30.00 | 24 |
| AA24 | بروش معدني | القطعة | 40.00 | 24 |
| AA25 | بروش دائري | القطعة | 30.00 | 24 |
| AA26 | صنوق فليكس | المتر المربع | 180.00 | 48 |
| AA27 | صنوق أكريليك | المتر المربع | 600.00 | 48 |
| AA28 | صندوق كلادينج | المتر المربع | 1200.00 | 48 |
| AA29 | كرت شخصي | القطعة | 200.00 | 72 |
| AA30 | بروشور | القطعة | 450.00 | 72 |
| AA31 | كرت ورقي | المتر المربع | 150.00 | 72 |
| AA32 | مغلف ورقي | القطعة | 5.00 | 72 |
| AA33 | مجلة | القطعة | 5.00 | 72 |
| AA34 | ستيل فضي | المتر الطولي | 750.00 | 150 |
| AA35 | PVC | المتر الطولي | 450.00 | 150 |
| AA36 | ستيل ذهبي | المتر الطولي | 750.00 | 150 |
| AA37 | اكريليك | المتر الطولي | 600.00 | 150 |
| AA38 | زنكور مضيء | المتر الطولي | 750.00 | 150 |
| AA39 | زنكور | المتر الطولي | 450.00 | 150 |
| AA40 | ستيل بدون بروز | المتر الطولي | 350.00 | 150 |
| AA41 | كلادينج سادة | المتر المربع | 180.00 | 150 |
| AA42 | كلادينج مموج | المتر المربع | 200.00 | 150 |
| AA43 | درع جلد | القطعة | 140.00 | 24 |
| AA44 | درع اكريليك | القطعة | 250.00 | 24 |
| AA45 | درع زجاج | القطعة | 100.00 | 24 |
| AA46 | درع تفصيل | القطعة | 80.00 | 24 |
| AA47 | درع سيف | القطعة | 800.00 | 24 |
| AA48 | درع خشبي | القطعة | 250.00 | 24 |
| AA49 | درع الرتبة | القطعة | 550.00 | 24 |
| AA50 | درع كريستال | القطعة | 60.00 | 24 |
| AA51 | درع مع مجسم | القطعة | 550.00 | 24 |
| AA52 | زجاج | القطعة | 180.00 | 24 |
| AA53 | جلد | القطعة | 220.00 | 24 |
| AA54 | فخمة | القطعة | 350.00 | 24 |
| AA55 | تفصيل | القطعة | 150.00 | 48 |
| AA56 | اكريليكك | المتر المربع | 350.00 | 24 |
| AA57 | ستاند معدني | المتر المربع | 180.00 | 24 |
| AA58 | تصميم | القطعة | 50.00 | 24 |

## 23.3 Historical starter categories

The original P001–P030 category list is retained here as historical seed traceability, not as the only current selectable catalog and not as a requirement to duplicate the active workbook records. Source V11 creates these with null price/inactive state; activation and price changes are catalog administration, not migration edits.

| Historical ID | Arabic product/service | Unit |
| --- | --- | --- |
| P001 | طباعة بنر | متر مربع |
| P002 | واجهات كلادينج | متر مربع |
| P003 | حروف بارزة مضيئة | قطعة |
| P004 | طباعة استيكرات | متر مربع |
| P005 | تركيب استيكر سيارات | خدمة |
| P006 | تصنيع ستاندات | قطعة |
| P007 | طباعة أعلام | قطعة |
| P008 | مطبوعات ورقية | قطعة |
| P009 | لوحات إرشادية | قطعة |
| P010 | طباعة تيشيرتات وملبوسات | قطعة |
| P011 | تصنيع دروع أكريليك | قطعة |
| P012 | طباعة أختام | قطعة |
| P013 | قواعد مكتب | قطعة |
| P014 | دروع كريستال | قطعة |
| P015 | تصميم هوية بصرية | خدمة |
| P016 | طباعة منتجات دعائية | قطعة |
| P017 | طباعة فلكس | متر مربع |
| P018 | طباعة استيكر شفاف | متر مربع |
| P019 | طباعة استيكر أرضيات | متر مربع |
| P020 | طباعة كانفاس | متر مربع |
| P021 | طباعة مباشرة على أكريليك | متر مربع |
| P022 | طباعة مباشرة على فوركس | متر مربع |
| P023 | طباعة بوسترات | قطعة |
| P024 | رول أب | قطعة |
| P025 | قص استيكر | متر مربع |
| P026 | قص وحفر ليزر | خدمة |
| P027 | تصميم جرافيك | خدمة |
| P028 | تغليف مطبوعات بطبقة حماية | متر مربع |
| P029 | تركيب لوحات | خدمة |
| P030 | تركيب مطبوعات على الجدران | متر مربع |

## 23.4 Qualification before commercial use

Validate active/inactive state, category, exact unit text, base price, dimensions, selected options, manual override and discount output against real agency jobs. Avoid importing the same catalog twice; identify records by stable IDs/codes rather than assuming a similar Arabic name is the same item. Do not edit already-applied seed migrations to change current selling prices. No catalog record implies stock counting, costing, supplier balances or procurement behavior.

Sources: [S04], [S16]. Portfolio-derived historical category provenance in the old KB is retained as history only; the earlier portfolio/logo PDFs were not re-supplied or independently re-evaluated in this reconciliation.

---

# 24. Operational procedures and release gates

## 24.1 Normal business workflow

Create an order with required customer contact, the appropriate buyer type, saved catalog/configured lines and verified totals. A pending order can produce a quotation without issuing/locking a legacy invoice. Cashiers record externally received installments or the full remaining amount; a non-final payment produces an installment receipt and PARTIALLY_PAID status. A final payment produces PAID status and the full-order tax-invoice-style preview through the payment document path. Keep the retained legacy invoice-issue action distinct and explain its permanent commercial lock if used.

Create production tasks from selected unclaimed saved lines of one creator-owned partially or fully paid order. Supply delivery hours and line-associated design/mockup resources; at least one DESIGN is required task-wide. The successful technician claimant alone closes the task as completed or failed with a reason. Task deletion does not release its permanent order-line claim. There is no independent new-task path in the public create controller and no hidden terminal-task reopening.

Managers maintain staff/permissions, catalog/settings where granted, price-review decisions, complaint decisions/replies and operations. Normal reports require explicit report grants, not a hard-coded manager-only assumption. A full refund is a protected manager declaration of an externally completed refund, only after full payment. Existing task links and archived financial/document history remain.

## 24.2 Preconditions for live data

Fix F01 complaint-file backup coverage and F02 installment-aware restore checks. Resolve build checksum/CI prerequisites and empty-installation recovery qualification. Align README, OpenAPI descriptions, acceptance definitions and release metadata with this implemented scope rather than adding missing historical amendments. Verify current hardware/OS/Docker support and measured storage, account startup, local HTTPS, LAN-only exposure and offline artifact availability.

Run current financial, ownership/state, authorization, file/complaint, document, reporting, persistence and recovery tests against the same release candidate. Approve real company/catalog/user configuration and printed samples. Keep development/rehearsal data separate. The source release gate remains unapproved until the actual mandatory gates have evidence and named approval; completing this KB does not approve the release.

## 24.3 Persistence and first-install distinction

Use the guarded production installer only for a verified new installation. Existing business data requires the approved upgrade/recovery workflow, not a clean-install reset. Preserve the explicit external DB volume, finalized files, protected configuration, TLS and backup credentials. Normal launch uses the installed production start script and must not create a second empty installation after losing the expected storage.

Before opening staff access, create an actual verified initial snapshot, prove the unattended backup task under the real account, and complete an isolated recovery rehearsal. An empty new database is a valid recovery case; do not insert fake payments solely to satisfy old sample-count assumptions. Record the same-PC risk boundary and any separately approved recovery copy.

## 24.4 Safe updates and recurring operation

Before an update, test the candidate on a restored copy, take a verified recovery point, preserve compatible prior release materials, pause business access and apply the reviewed migration/image workflow. Confirm readiness, permissions, documents, money and files before reopening. An older application image is not a safe rollback against an incompatible newer schema; use the tested compatible rollback or controlled recovery procedure.

Each working day check service health, actual backup cutoff, failed work and storage. Reconcile recorded payments/refunds against external evidence. Check repository integrity and retention, rehearse recovery periodically and after schema/file/backup changes, maintain certificates/credentials/platform through tested releases, and keep operator instructions current. These are operational duties, not claims that the uploaded source has already carried them out.

Sources: [S03–S15], existing setup/start/update/recovery scripts. Detailed sequence: updated ToDo sections 1–25; optional future expansion: ToDo section 26.

---

# 25. Decision reconciliation, limitations and source references

## 25.1 Reconciliation register

This register replaces the old chain of contradictory amendments. Earlier decisions retain historical provenance, not authority to reverse the current implementation. The following changes are documentation corrections unless specifically identified as a demonstrated code defect.

| Topic | Superseded statement | Current disposition |
| --- | --- | --- |
| Authority | Historical KB was treated as a mandatory implementation specification. | Latest explicit instructions, then executable current source. KB-only discrepancies are documentation drift unless an independent defect is shown. |
| Customer inputs | Name/mobile were optional for all new orders. | Current create/update requires customer name and valid mobile; retain historical reads. |
| Pricing | 0/5/10/20 discounts; no dimensions; all manual prices exclude all discounts. | 0/5/10; configured count/dimensions/options; distinguish legacy manual mode from configured manual line plus general discount. |
| Financial state | Exactly three statuses and one full payment per order. | Four statuses, multiple installments and one receipt per payment; full refund after fully paid. |
| Documents | Invoice issuance/printing was the only normal order-document workflow. | Unpaid quotation, partial receipt, final full-order preview; retained legacy issue APIs; derived status-stamped downloads. |
| Task relationship | Independent tasks; no order foreign key; failed lines freely reusable. | Required linked eligible order lines, delivery hours, line resources and permanent claims; historical unlinked reads retained. |
| Files | 100,000,000-byte uploads and only task references. | 20,000,000 bytes; task and complaint file consumers; recovery code still needs complete complaint-file coverage. |
| Catalog | Only 30 inactive unpriced starters. | 58 active priced workbook records plus historical starters and later option migrations; verify actual live data. |
| Manager accounts | Earlier governance summaries did not distinguish the current safety invariant. | Multiple protected managers are allowed; at least one active usable manager must remain. |
| Provenance | Earlier documentation overstated the scope of recorded history. | Preserve implemented financial actor/time attribution and order-review events. |
| Restore UI | Verification and live cutover were conflated. | BACKUP and isolated RESTORE_VERIFY are implemented; real cutover is a separately controlled host procedure. |
| Reports/dashboard | All reports manager-only; simple paid-only calculations. | Explicit delegated report grants; separate permission-scoped dashboard; installment-aware financial position and final-payment monthly-sales rule. |
| Events | Every payment necessarily emits an event within two seconds. | Final payment emits ORDER_PAID; non-final installments use current tracking polling. Faster events are optional. |
| Backup copy | Prior ToDo imposed a second physical device without a new scope decision. | Same-PC local repository remains the requested baseline. Independent copy is recommended and conditional on approval. |
| Recovery defects | Older validators implicitly required the old one-payment model. | Retain current installment/complaint features and fix backup/restore code to protect their complete current state. |
| Performance/support | Old defaults and historical PASS statements were treated as current verification. | Separate source configuration, proposed benchmarks, actual host support checks and release-bound executed evidence. |

## 25.2 Known limitations and remaining corrections

F01 complaint-file backup inclusion and F02 installment-aware restore validation are demonstrated source mismatches within existing functionality and remain pre-live corrections. The KB checksum mismatch, CI prerequisite, old release metadata and minimum-sample recovery assumptions also require release work. Optional section 26 is separate from current release qualification. Non-final-payment events remain separately scoped.

This as-implemented KB does not promise recovery from loss of the same PC/disk, unlimited file retention, statutory invoicing/accounting compliance, automatic settlement verification, instant polling-based cross-client updates or untested pre-login availability. It does not prohibit separately approved changes; it prevents historical proposals from silently becoming required new scope.

## 25.3 Source baseline and provenance

Revision date: **4 October 2026**. Baseline archive: `rowad(7).zip`, SHA-256 `cdb41bb3be09b41318f7539f4c80d923cecd49071af139110ae7e822e21ccc43`. It is byte-for-byte identical to the previously supplied `rowad(6).zip`; the new filename does not represent a code change. Embedded Git HEAD: `f766f2a707ce336fdc6f4cc8cf7593511aab155a`. The uploaded working tree, not HEAD alone, is the reference.

Input documents: `KNOWLEDGE_BASE(8).md` (SHA-256 `20cf6f997bab8a36502ac2ce60b4bf9f6de439bebe2e35a51ae4dfb1dad0d3fe`) and `Productionn-Live ToDoList.docx` (SHA-256 `f38c0d5af5256f534509600d0ee439fad8cd5ed9ad5abc6f1da85fd9303eaead`). Company/branding history and initial workload assumptions are retained with their provenance; current behavior is grounded in executable files, not in unavailable earlier questionnaires or assumed live database contents.

The original KB's external references are historical technical context. This update does not claim to have reverified current vendor releases, support, licensing or legal rules. Actual external support and compliance checks, when applicable, remain explicit deployment or separate-scope tasks. Source paths below are relative to the correctly expanded archive.

## 25.4 Implementation reference index

### S01

- `backend/pom.xml`
- `frontend/package.json`
- `deployment/compose.yaml`

### S02

- `backend/src/main/java/com/rowad/identity/AuthorizationPolicy.java`
- `backend/src/main/java/com/rowad/identity/ImplementedPermissions.java`
- `backend/src/main/java/com/rowad/identity/AdministrationSafetyService.java`
- `backend/src/main/resources/db/migration/V11__initial_seeds.sql`

### S03

- `backend/src/main/java/com/rowad/shared/api/OrderCreateRequestDto.java`
- `backend/src/main/java/com/rowad/orders/OrderUpdateRequest.java`
- `backend/src/main/java/com/rowad/orders/BuyerBilling.java`
- `backend/src/main/java/com/rowad/orders/OrderPolicy.java`

### S04

- `backend/src/main/java/com/rowad/orders/pricing/OrderPricingService.java`
- `backend/src/main/java/com/rowad/orders/pricing/ConfiguredOrderPricing.java`
- `backend/src/main/java/com/rowad/orders/pricing/PricingModeResolver.java`
- `backend/src/test/java/com/rowad/orders/pricing/ConfiguredOrderPricingTests.java`

### S05

- `backend/src/main/java/com/rowad/payments/PaymentService.java`
- `backend/src/main/java/com/rowad/payments/PaymentAllocation.java`
- `backend/src/main/java/com/rowad/payments/RefundRepository.java`
- `backend/src/main/resources/db/migration/V42__partial_order_payments.sql`

### S06

- `backend/src/main/java/com/rowad/documents/OrderQuotationService.java`
- `backend/src/main/java/com/rowad/documents/ReceiptSnapshotFactory.java`
- `backend/src/main/java/com/rowad/documents/DocumentPdfController.java`
- `frontend/src/features/orders/orderPrintDocument.ts`

### S07

- `backend/src/main/java/com/rowad/tasks/TaskDetailController.java`
- `backend/src/main/java/com/rowad/tasks/TaskDraftService.java`
- `backend/src/main/java/com/rowad/tasks/TaskOrderPaymentPolicy.java`
- `backend/src/main/resources/db/migration/V32__retain_order_line_task_claims.sql`
- `backend/src/main/resources/db/migration/V40__task_order_line_resources.sql`
- `backend/src/main/resources/db/migration/V43__require_payment_for_task_order_lines.sql`

### S08

- `backend/src/main/java/com/rowad/tasks/files/UploadPolicy.java`
- `backend/src/main/java/com/rowad/tasks/files/TaskAttachmentService.java`
- `backend/src/main/java/com/rowad/tasks/files/FileCleanupWorker.java`
- `backend/src/main/resources/upload-policy.properties`
- `backend/src/main/resources/application.yaml`

### S09

- `backend/src/main/java/com/rowad/complaints/ComplaintController.java`
- `backend/src/main/java/com/rowad/complaints/ComplaintService.java`
- `backend/src/main/resources/db/migration/V46__require_complaint_decision_reply.sql`

### S10

- `backend/src/main/java/com/rowad/orders/OrderReviewService.java`
- `backend/src/main/resources/db/migration/V35__order_review_workflow.sql`
- `backend/src/main/resources/db/migration/V39__allow_locked_order_review_decisions.sql`

### S11

- `backend/src/main/java/com/rowad/dashboard/DashboardService.java`
- `backend/src/main/java/com/rowad/reporting/ReportQueryDispatcher.java`
- `backend/src/main/java/com/rowad/reporting/CurrentFinancialPositionQuery.java`
- `backend/src/main/java/com/rowad/reporting/ReportRegistry.java`

### S12

- `frontend/src/app/router.tsx`
- `frontend/src/features/orders/PaymentTrackingPage.tsx`
- `frontend/src/shared/events/eventQueryPolicy.ts`
- `backend/src/main/java/com/rowad/notifications/DomainEventWriter.java`

### S13

- `backend/src/main/java/com/rowad/operations/OperationsController.java`
- `backend/src/main/java/com/rowad/operations/BackupCommandService.java`
- `deployment/scripts/backup.ps1`
- `deployment/scripts/Register-BackupSchedule.ps1`

### S14

- `deployment/maintenance-entrypoint.sh`
- `deployment/scripts/Build-RecoveryManifest.ps1`
- `deployment/scripts/Restore-Host.ps1`
- `deployment/scripts/restore-drill.ps1`

### S15

- `deployment/scripts/build.ps1`
- `.github/workflows/ci.yml`
- `docs/release-gate.txt`
- `Start-Rowad.ps1`
- `deployment/scripts/start.ps1`
- `deployment/scripts/setup.ps1`

### S16

- `backend/src/main/resources/db/migration/V11__initial_seeds.sql`
- `backend/src/main/resources/db/migration/V22__workbook_catalogue.sql`
- `backend/src/main/resources/db/migration/V41__acrylic_thickness_options.sql`
- `backend/src/main/java/com/rowad/catalog/CatalogRepository.java`

### S17

- `backend/src/main/java/com/rowad/identity/PasswordService.java`
- `backend/src/main/java/com/rowad/identity/SessionPolicy.java`
- `backend/src/main/java/com/rowad/identity/SecurityConfig.java`
- `backend/src/main/java/com/rowad/shared/commands/CommandOperation.java`

### S18

- `backend/src/main/java/com/rowad/shared/api/OpenApiCatalog.java`
- `backend/src/main/java/com/rowad/shared/api/TaskCreateRequestDto.java`
- `backend/src/main/java/com/rowad/shared/api/TaskAttachmentRequestDto.java`
- `backend/src/main/java/com/rowad/shared/api/OrderItemRequestDto.java`


## 25.5 Adopting this revision

Replace the project's `docs/KNOWLEDGE_BASE.md` with this document after review. Update linked documentation and acceptance definitions to these current rules. Record the new file's SHA-256 and refresh the expected build checksum in a reviewed code change; do not disable the check. The delivery manifest records the exact output hashes outside this file to avoid a self-referential checksum.

The supplied code, migrations, Docker configuration, user database and installed deployment are unchanged by this documentation package. Required fixes in the ToDo list still need implementation and qualification. Future business changes should update the source, tests, KB and launch checklist together, with the explicit new instruction taking precedence.




---

# 26. Optional future scope

These entries correspond to optional ToDo section 26, items 201–204. They are
absent from the frozen executable baseline and are not current go-live blockers,
mandatory acceptance criteria, migration demands or implementation commitments.
They enter a future release only under a new explicit user scope decision.

| Item | Optional feature | Current baseline and future boundary |
| --- | --- | --- |
| 201 | Exactly-one-System-Manager policy | Current code allows multiple protected managers with last-usable-manager protection. A future restrictive policy needs explicit approval and defined transfer, recovery and migration behavior. |
| 202 | Generic immutable API attempt/result auditing and protected log page/API | Current code has financial actor/time attribution and `order_review_event` history. A future generic store, `audit.read`, or `/api/v1/admin/audit` route needs separately approved coverage, redaction, access, retention, failure and performance rules. |
| 203 | Browser-triggered development live database replacement | Current UI queues BACKUP and isolated RESTORE_VERIFY, leaving live data in place during verification. A future `/api/v1/admin/operations/restore-live` route needs explicit development-only scope, verification, access closure, preserved prior state and rollback. It does not authorize production replacement. |
| 204 | Durable event for every installment and broader cross-client invalidation | Current non-final payments return balances to the initiator; payment tracking polls every 15 seconds. Final payment emits ORDER_PAID. A new durable event for each installment is optional, separately approved scope, not an automatic launch prerequisite. Incorrect returned/refetched balances or unsafe retries remain defects in existing functionality. |

Controlled host recovery remains an existing separately authorized operating
procedure. Required complaint-file recovery and installment-aware restore fixes
protect current functionality and remain in section 19; they are not moved here.

**End of current-implementation knowledge base.**
