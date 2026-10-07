# Rowad — System Knowledge Base
## Arabic-only order, payment-status and production-task management

**Company:** شركة رواد التقدم للدعاية و الإعلان  
**Specification version:** 1.0 · **Date:** 20 September 2026  
**Status:** Build specification, not implemented or tested software.  
**Deployment boundary:** One Windows 10 host, Docker Desktop, local network only.

This document is the implementation baseline for the MVP. The application is Arabic-only; the technical documentation and internal programming identifiers may use English. User-facing screens, validation, notifications, invoice and receipt content, reports, and permission descriptions must be Arabic. There is no language switch or second-language feature.

**26 September 2026 amendment — order-linked tasks:** The later user requirement supersedes every statement below that describes tasks as independent of orders. A new task must select one or more saved, unclaimed items from one order created by the task creator. The task reads the item's identity, quantity, specifications and amount from the saved order line; users cannot enter or alter separate task-item values. An order item may be claimed for task creation only once, even if a draft task is later deleted. Linked order contents cannot be edited or deleted. A technician may see production specifications but not commercial amounts without order-read permission. Existing historical tasks without an order link remain readable.

**27 September 2026 amendment — acrylic catalogue pricing:** The `اكريليك` catalogue item (`AA37`) offers three mutually exclusive thickness conditions: `هل السماكة 6مم` prices its unit at 2× the catalogue price, `هل السماكة 8مم` at 2.7×, and `هل السماكة 10مم` at 3×. The server verifies each selected option and saves its applied price and specification on the order line. Previously saved order prices remain unchanged.

**27 September 2026 amendment — complaints:** Any signed-in user may submit a complaint with a type, title, body, and zero to ten optional files. The user may choose whether the complaint is anonymous in the manager-facing application; anonymous submissions omit the creator name from manager responses, while the server retains the authenticated account for upload ownership and abuse investigation. Only a protected system manager with `complaints.read` may list complaints, read details, or download their files. The ten fixed Arabic categories cover orders/customer service, print quality, design, delays, billing, payment/refund, delivery/installation, staff conduct, the system/files, and other issues.

**28 September 2026 amendment — complaint lifecycle:** This supersedes the manager-only read rule above for a complaint's own creator. A complaint starts pending. A protected system manager with `complaints.read` may accept or reject a pending complaint exactly once, with a required written reply; the decision, reply, actor, and time are saved together. Its creator can list and read their own complaints, including anonymously submitted ones, view the decision and manager reply, and download their own attachments. Other users cannot access those complaints. The manager list supports server-side status, type, anonymous/named, title/body search, and creation-date filters and defaults to pending complaints; its filter card starts collapsed.

## Contents

1. Authority, scope and confirmed requirements
2. Implementation defaults and ambiguity resolutions
3. Company details and Arabic presentation
4. Architecture and technology decisions
5. Roles, permissions and authorization
6. Order lifecycle and numbering
7. Prices, discounts and VAT calculations
8. Invoice issuance, printing and receipts
9. Payment confirmation and refunds
10. Tasks, ownership and state transitions
11. Attachments and Adobe-format handling
12. Screens, interactions and visual identity
13. Manager analytics and report definitions
14. Database specification and integrity rules
15. API contract
16. Live updates and sound notifications
17. Security and offline behavior
18. Host deployment and resource budget
19. Persistence, daily backup and recovery
20. Nonfunctional requirements
21. Acceptance tests
22. Implementation plan and repository structure
23. Initial product and service catalog
24. Operational procedures and release gates
25. Decision register, exclusions and sources

# 1. Authority, scope and confirmed requirements

## 1.1 Source precedence

The user's latest numbered answers override the earlier questionnaire and original requirements wherever they conflict. The uploaded **LogoSpecs.pdf** is authoritative for the updated logo and its usage rules. **RowadPortfolio(1).pdf** is a secondary reference for the agency's services and premium visual direction, not a source of replacement company details. Public technical documentation supports platform limitations; it does not add business requirements.

In particular, the manager is no longer completely read-only: the manager has administration privileges and may mark paid orders refunded, while remaining read-only for ordinary order/task content unless separately assigned another role.

**Confirmed** means explicitly requested. **Default** means a concrete implementation choice made to complete the design. Defaults can be changed before development; they are not presented as previously approved user decisions.

## 1.2 Purpose

Provide one shared local application in which employees create orders and production tasks, cashiers record full or partial order payments, technicians process a shared task queue, and managers review activity and administer the system.

This is an **order and financial-status management system**, not a general ledger or full accounting package. Payment takes place outside this system. The current paid printout is a ZATCA-style tax-invoice preview generated locally; it is not cleared, reported, or integrated with Fatoora. The owner plans to add ZATCA API integration later.

## 1.3 Included functionality

| Area | Confirmed behavior |
| --- | --- |
| Interface | Arabic only, right-to-left; accessible from authenticated LAN browsers. |
| Orders | Multiple catalog lines, quantity, VAT-inclusive prices, optional customer name and mobile number. |
| Pricing | Catalog prices; 0%, 5% or 10% order discount; alternatively manual pricing. |
| Order statuses | Pending payment, partially paid, paid, refunded. |
| Printable order documents | A saved unpaid order prints a non-tax quotation. Each partial payment has its own receipt; full payment makes the full-order tax-invoice preview available. |
| Payments | Cashiers record an exact positive amount up to the remaining balance against the same order number; no gateway or payment method is stored. |
| Refunds | Manager-only full refund marking. Preserve the order, exclude it from current net totals. |
| Tasks | Independent of orders; description, production condition, design and finished-product mockup attachments, application options. |
| Production | Shared queue; Created → InProgress → Completed or Failed. Only the claiming technician closes the task. |
| Administration | Managers manage users, roles, role permissions, products and services. Multiple roles per user. |
| Analytics | Manager views with filters and PDF export of every report type. |
| Updates | Automatic list updates and sound notifications. |
| Deployment | React, Spring Boot, PostgreSQL; Docker Compose on Windows 10; no cloud. |
| Workload | Approximately 10 PCs/users simultaneously, 100 orders and 50 tasks per day. Accounts have no fixed licensed cap. |
| Backup | Automatic daily backup to a non-cloud Desktop folder on the same PC. |

## 1.4 Excluded functionality

No expenses, purchases, supplier balances, inventory, accounting journals, profit calculation, bank reconciliation, electronic payments, payment methods, partial refunds, official electronic-invoice transmission, ZATCA clearance/reporting, email/SMS/WhatsApp, cloud storage, customer portal, delivery/order-fulfilment statuses, technician reassignment, reopened tasks, task cancellation state, recycle bin, or comprehensive edit-history module.

Do not introduce these as hidden dependencies. A later feature request requires a revised scope and database migration.

# 2. Implementation defaults and ambiguity resolutions

These defaults make the specification executable without another discovery round.

| ID | Default decision | Reason / boundary |
| --- | --- | --- |
| D01 | Employees see their own orders and tasks. Cashiers see every order and task. Technicians see every task but no order financial data. | Preserves original ownership rules and the user's cashier clarification. |
| D02 | Employees issue invoices for their own orders; cashiers may issue invoices for any order. Managers only print unless holding another role. | Invoice-issuance roles were not explicitly settled. Issuance never permits editing someone else's order. |
| D03 | Content can be edited/deleted only while an order is pending payment **and** has no issued invoice, by its creator with the required permission. | Satisfies both the unpaid-only rule and the later invoice lock. |
| D04 | The normal print path is quotation while pending payment and tax-invoice preview after full payment. The old prepayment invoice command and retained receipts remain for historical compatibility. | Printing either document has no payment or order lifecycle effect. |
| D05 | Manual pricing and preset order discounts are mutually exclusive. Manual mode exposes each line's VAT-inclusive unit price. | Interprets the user's “or enter the price manually.” |
| D06 | Quantity has up to three decimal places. Pricing is unit price × quantity; no dimension calculator. | Allows square metres without adding production-estimation scope. |
| D07 | The mockup is a reference showing the expected finished product, uploaded while the task is Created. It is not a post-completion proof upload. | The wording describes the appearance after completion; locking rules prevent employee uploads later. |
| D08 | At least one design attachment is required. Mockups, description, production condition and application options are optional. | Keeps creation practical while ensuring there is production material. |
| D09 | Application options are multi-select. Their values are copied into the task; they do not change any order price. | Orders and tasks are entirely separate. |
| D10 | Maximum attachment size is exactly 20,000,000 bytes per file; maximum 10 files per task, uploaded separately. | Makes “20 MB” and request limits unambiguous. |
| D11 | A4 portrait and the normal browser print dialog for quotation and tax-invoice preview. | No special printer integration. |
| D12 | User deletion becomes deactivation when records reference that user. Referenced catalog items are retired, not removed from history. | Prevents broken attribution and historical records. Unused records may be hard-deleted. |
| D13 | Normal business deletion is permanent in the live application; no restore button or generic audit-history screen. | Reflects the user's rejection of recoverable deletion. Existing backup snapshots follow their retention policy. |
| D14 | Live dashboard totals exclude refunded orders; date-range payment reports preserve payment and refund events on their actual dates. | Prevents historical totals from being silently rewritten or refunds counted twice. |
| D15 | Gregorian dates, Riyadh time, SAR amounts displayed as ر.س, Latin digits for order identifiers and phone numbers. | Arabic-only text does not require changing technical identifiers or digit shapes. |
| D16 | Daily backup starts at 03:00 Riyadh time; retain 14 daily, 8 weekly and 12 monthly snapshots. | Proposed operational settings, not user-specified retention. |
| D17 | HTTPS with a locally issued certificate; one trusted local entry point. | LAN access alone is not an authentication or transport-security control. |
| D18 | No compulsory refund reason; an optional note and a confirmation dialog. Failure reasons are mandatory. | Keeps refund marking a simple manager action as requested. |
| D19 | The system manager role and at least one active manager are protected from removal. Refund authority cannot be granted outside the manager role. | Prevents administrative lockout and preserves the manager-only refund requirement. |
| D20 | Starter catalog contains names/units but no invented prices; items start inactive until the manager supplies prices and activates them. | No business prices were provided. |

# 3. Company details and Arabic presentation

## 3.1 Company record

| Field | Value |
| --- | --- |
| Legal display name | شركة رواد التقدم للدعاية و الإعلان |
| Commercial registration | 1009047542 |
| VAT registration | 312329387200003 |
| Address, exactly as supplied | الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢ |
| Currency | SAR, displayed as ر.س |
| VAT rate in this MVP | 15%, included in entered prices |
| Time zone | Asia/Riyadh |
| Interface language and direction | Arabic, RTL |
| Logo source | LogoSpecs.pdf, updated identity |

The spelling **صاحية اللبن** is preserved; do not silently replace it with another spelling or the different address shown in the portfolio. The manager can correct company settings before first issuance. Do not import the portfolio's phone, email or web address into documents without approval. Keep these optional settings blank.

Company name, registration values, address and logo are snapshotted into each issued document. Later settings changes affect future documents only.

## 3.2 Arabic vocabulary

| Internal concept | User-facing Arabic |
| --- | --- |
| Application | نظام رواد لإدارة الطلبات والمهام |
| Employee | موظف |
| Cashier | أمين الصندوق |
| Manager | مدير |
| Print technician | فني طباعة |
| Orders / tasks | الطلبات / المهام |
| Pending payment / partially paid / paid / refunded | بانتظار السداد / مدفوع جزئياً / مدفوع / مسترد |
| Created / In progress / Completed / Failed | جديدة / قيد التنفيذ / مكتملة / فاشلة |
| Issue invoice / print invoice | إصدار الفاتورة / طباعة الفاتورة |
| Print receipt | طباعة الإيصال |
| Confirm payment / mark refunded | تأكيد السداد / تأكيد الاسترداد |
| Condition / finished-product mockup | شروط التنفيذ / نموذج المنتج النهائي |
| Start / complete / fail task | بدء التنفيذ / إكمال المهمة / تسجيل فشل المهمة |
| Activate sound | تفعيل التنبيهات الصوتية |
| Reports / export PDF | التقارير / تنزيل التقرير بصيغة PDF |
| Read-only order notice | هذا الطلب مقفل ولا يمكن تعديل بياناته. |
| No matching records | لا توجد نتائج مطابقة. |
| Connection lost | انقطع الاتصال بالخادم المحلي. لم يتم حفظ أي تغييرات جديدة. |

Normalize Arabic-Indic and Persian digits to ASCII at input boundaries. Mobile numbers are stored as exactly ten digits matching `^05[0-9]{8}$`, displayed as `05x xxx xxxx`. Blank is allowed; a partially entered or malformed number is not. The same phone may appear on multiple orders; it is not a unique customer identifier. No separate customer-management module is required.

Identifiers and mixed-direction fragments use isolated left-to-right spans inside the RTL layout. User-entered names and filenames are retained as entered; an Arabic-only interface must not corrupt English filenames, brands or technical file extensions.

# 4. Architecture and technology decisions

## 4.1 Deployment topology

```text
Authorized LAN browsers (up to 10 simultaneous users)
                     |
             HTTPS: host LAN IP
                     |
           web: Nginx + built React files
                     |
          /api/* + event stream proxy
                     |
            app: one Spring Boot process
          /          |                  \
 PostgreSQL      attachment directory   local PDF renderer
   db             on Windows host      (bundled Chromium)

Windows Scheduled Task -> backup script -> local Desktop backup repository
All components run on the same PC. No cloud, public domain or WAN service.
```

Use a **modular monolith**, not microservices. One backend owns transactions, authorization and calculations. REST handles commands/queries; Server-Sent Events (SSE) pushes changes. PostgreSQL is the sole business-data authority. No Redis, message broker, object-storage server, Kubernetes, Elasticsearch or external identity service is needed.

Three long-running containers are sufficient: `web`, `app`, `db`. A prebuilt maintenance container runs only during backup/restore if needed. The PDF worker is a bounded component of `app`, not a public service. Windows Task Scheduler invokes Docker from the host; the application never receives the Docker socket.

## 4.2 Technology baseline

| Layer | Selected baseline |
| --- | --- |
| UI | React 19.3, TypeScript, Vite; static production build. |
| UI state | React Router, TanStack Query; form validation with Arabic messages. Lock compatible exact dependency versions during implementation. |
| Styling | Local CSS/design tokens, RTL-first components, locally bundled Almarai font. |
| Backend | Java 21, Spring Boot 4.1.1, Spring MVC, Spring Security, Bean Validation. |
| Data access | Spring Data JPA, PostgreSQL JDBC, Flyway migrations. |
| Database | PostgreSQL 17.11 baseline, UTF-8. |
| Authentication | Server-side sessions using Spring Session JDBC; no token in localStorage. |
| PDF | Playwright for Java with bundled Chromium, locally rendered Arabic HTML/CSS. |
| Front proxy | Nginx with pinned stable image, local TLS certificate, static assets and API proxy. |
| Packaging | Docker Compose; Linux amd64 images built and verified before offline installation. |
| Backup | PostgreSQL custom-format dump plus local restic snapshot of dump, uploads and recovery configuration. |

React, Spring Boot and PostgreSQL versions above are selected against official pages retrieved for this specification, not a promise that they remain the latest. Spring Boot documents Java 17+ support for the selected release. Use a tested lockfile/image digest manifest and update deliberately, never floating `latest` tags. [R01–R03]

Playwright provides Chromium PDF generation; Arabic layout correctness is an acceptance-test responsibility, not something assumed from choosing a renderer. [R04]

## 4.3 Backend modules

`identity` manages authentication, roles and sessions. `catalog` owns products/services and prices. `orders` owns line snapshots and order rules. `documents` owns immutable invoice/receipt snapshots and PDF jobs. `payments` owns installment events and refunds. `tasks` owns technician claims and attachments. `reporting` provides manager-only read models. `notifications` owns event delivery. `operations` exposes local health and backup status.

Modules share one database but mutate their data through application services. Controllers never contain financial rules. React never decides permissions or authoritative totals. Avoid generic entity-save endpoints that can bypass state transitions.

# 5. Roles, permissions and authorization

## 5.1 Seed role matrix

“Own” always means `created_by == authenticated_user.id`, not “belongs to someone with the same role.” All grants remain subject to lifecycle rules.

| Action | Employee | Cashier | Manager | Technician |
| --- | --- | --- | --- | --- |
| Create an order | Yes | Yes | No | No |
| Read orders | Own | All | All | No |
| Track partially paid orders and customer balances | No | All | All | No |
| Review manually priced orders | No | No | All | No |
| Edit/delete an eligible order | Own | Own | No | No |
| Issue invoice | Own | All | No | No |
| Print invoice or existing receipt | Own | All | All | No |
| Record a full or partial payment | No | All | No | No |
| Mark paid order refunded | No | No | All | No |
| Create a task | Yes | Yes | No | No |
| Read tasks and attachments | Own | All | All | All |
| Edit/delete Created task | Own | Own | No | No |
| Claim Created task | No | No | No | Yes |
| Complete/fail task | No | No | No | Assigned self only |
| Financial/task analytics and PDF reports | No | No | All | No |
| Manage users, roles and permissions | No | No | Yes | No |
| Manage catalog/company settings | No | No | Yes | No |
| View backup health | No | No | Yes | No |

A manager who is also an employee can create orders/tasks and edit their own eligible records. A manager who is also a cashier can confirm payments. Neither combination permits editing an issued/paid order or another employee's draft. The default manager alone cannot rewrite production instructions or complete another technician's task.

## 5.2 Permission catalog

Store stable keys with Arabic names/descriptions. The manager can create roles and select from implemented permissions; typing a new permission name does not create a new backend capability.

```text
orders.create                 إنشاء الطلبات
orders.read.own               عرض طلباتي
orders.read.all               عرض جميع الطلبات
orders.update.own             تعديل طلباتي المؤهلة
orders.delete.own             حذف طلباتي المؤهلة
orders.review                 مراجعة أسعار الطلبات اليدوية
invoices.issue.own            إصدار فواتير طلباتي
invoices.issue.all            إصدار فواتير جميع الطلبات
documents.print.own           طباعة مستندات طلباتي
documents.print.all           طباعة مستندات جميع الطلبات
payments.confirm              تأكيد السداد
refunds.confirm               تأكيد الاسترداد

tasks.create                  إنشاء المهام
tasks.read.own                عرض مهامي
tasks.read.all                عرض جميع المهام
tasks.update.own              تعديل مهامي الجديدة
tasks.delete.own              حذف مهامي الجديدة
tasks.start                   بدء تنفيذ المهام
tasks.complete.assigned       إكمال المهام المسندة إلي
tasks.fail.assigned           تسجيل فشل المهام المسندة إلي

reports.read                  عرض التقارير
reports.export                تصدير التقارير
users.manage                  إدارة المستخدمين
roles.manage                  إدارة الأدوار والصلاحيات
catalog.manage                إدارة المنتجات والخدمات
settings.manage               إدارة إعدادات الشركة
operations.read               عرض حالة التشغيل والنسخ الاحتياطي
```

Seed cashier permissions explicitly rather than relying on mutable role inheritance. A user's effective grant set is the union of their active roles. A missing grant means denied; no explicit-deny system is needed. Record ownership and invariant guards cannot be overridden by adding a role. Require system-manager membership as well as `refunds.confirm` for refunds and `orders.review` for manual-price review. Reserve user/role administration for the manager role in the MVP. Role names elsewhere describe the seeded access model. The manager may delegate other implemented, non-protected permissions through custom roles; financial/report access still requires its explicit grants. Refunds, manual-price review, and user/role administration additionally require protected manager membership, even when a custom role contains the corresponding permission key.

Do not expose `orders.update.all`, `orders.delete.all`, task reassignment, task reopening, invoice editing or refund reversal: these capabilities do not exist in this version.

## 5.3 Administrative safety

Require at least one active manager at all times, enforced under a database lock so two simultaneous changes cannot remove both last managers. The protected manager role cannot be deleted; other roles can be edited, renamed and deleted after affected assignments are resolved. Permission keys are migration-managed; their role assignments are manager-managed.

Never hard-delete a user with historical references. Deactivate them and revoke their sessions. Prevent routine deactivation/removal of execution permissions while that user owns an InProgress task; report the task IDs that must be closed first. There is deliberately no hidden manager takeover. Emergency account compromise may still require immediate account revocation, leaving such tasks blocked until the same identity is securely restored or a later approved rule changes ownership.

Changing roles, disabling an account or resetting its password revokes affected sessions. Authorization is checked at the backend for every read, write, attachment download and PDF download. Hiding a button is not authorization.

# 6. Order lifecycle and numbering

## 6.1 Order fields

Each order contains immutable internal UUID, eight-digit business number, creator, creation/update timestamps, version, optional customer name/mobile, pricing mode, discount percentage, one to 100 lines, calculated totals, and financial status. Optional buyer VAT number and buyer address may be supplied for invoice presentation; they are not required for this internal system. No task ID, fulfilment status, delivery workflow or payment method is stored.

Each line stores catalog reference, copied Arabic item name, copied unit, copied catalog price, applied VAT-inclusive unit price, quantity, optional short specification note, discount allocation, taxable base and VAT. Snapshots prevent later catalog changes from rewriting historical orders.

## 6.2 Financial state machine

```text
PENDING_PAYMENT  ->  PARTIALLY_PAID  ->  PAID  ->  REFUNDED
        \___________________________->  PAID
```

Display these as بانتظار السداد, مدفوع جزئياً, مدفوع and مسترد. Creation sets pending payment. A cashier-capable account may record one or more positive installments against the existing order, up to its remaining balance. Each installment advances the version; the final one marks the order paid. Commercial lines freeze after the first installment. Only a manager confirms the full refund. No transition reverses.

Invoice issuance is separate metadata: `invoice_id == null` versus an existing issued document. It is not a fourth order status.

## 6.3 Edit and delete guards

An order's content may change only when all of the following hold: it belongs to the actor; the actor has the corresponding own-order permission; status is pending payment; no invoice has been issued; and the supplied version is current.

The same conditions apply to deletion. Hard-delete the eligible order and its lines in one transaction; do not recycle its number. No delete action is available for paid/refunded or issued orders. The “uneditable” rule freezes customer, item, quantity, pricing and other commercial content, while explicitly allowed payment/refund state transitions and document-generation metadata remain possible.

An invoice issued for an unpaid order locks it permanently in this MVP. Because cancellation/credit adjustments are handled outside this system and no internal void state was requested, an erroneously issued unpaid order cannot be corrected, deleted or marked refunded here. This operational limitation must be visible in the issue confirmation dialog and training; do not invent a cancellation workflow.

## 6.4 Number generation

Use a PostgreSQL sequence starting at 0, minimum 0, maximum 99,999,999, increment 1, `NO CYCLE`. Format as eight zero-padded characters. The first order is `00000000`; the last permitted number is `99999999`. Return the formatted value as a JSON string, not a numeric value.

```sql
CREATE SEQUENCE order_number_seq
  AS bigint INCREMENT BY 1 MINVALUE 0 MAXVALUE 99999999
  START WITH 0 NO CYCLE CACHE 1;
```

Allocate numbers only on order creation at the backend. Never use `COUNT(*) + 1` or `MAX(number) + 1`. Enforce uniqueness in the database. Sequence gaps from failed transactions or deleted drafts are permitted; PostgreSQL sequences do not provide gapless allocation. [R05]

When exhausted, block creation with an Arabic error and leave existing records usable. Never wrap to zero. After restoring an older backup, reconcile the sequence against the highest known previously allocated/printed number before enabling new creation; restored database state alone cannot prove that post-backup numbers were never issued.

Invoice and receipt numbers use separate internal sequences and namespaces, for example `I-00000001` and `R-00000001`. These are internal identifiers, not ZATCA identifiers. They never replace the required order number or share its counter.

## 6.5 Manual-price review

Any line with a manually entered unit price marks the order for manager review. The manual-price fact remains visible after review. A manager with the protected `orders.review` grant sees these orders on the standalone `/order-reviews` page; the default queue shows pending and investigating orders, with filters for each state, accepted orders and all reviews. The reviewer can accept the price or flag the order again for further investigation. Investigation requires a written reason; an accepted order can be reopened when new information appears. Each decision records the reviewer, time, note and order version in an append-only history. Competing decisions use the separate `reviewVersion` in `If-Match` to prevent overwriting a newer price or review result. A commercial order edit increments `reviewVersion` and restarts review; invoice, payment and refund actions do not change it. A stale review decision refreshes the displayed details and requires the manager to inspect them before deciding again.

Review state is independent of financial status: `PENDING`, `INVESTIGATING` or `ACCEPTED` for manually priced orders, and `NONE` otherwise. The review flag does not block invoicing, payment or production. If an eligible draft is edited, its review decision resets to `PENDING` when a manual price remains, or `NONE` when no manual price remains; the earlier decision stays in history. An order with review history cannot be deleted.

# 7. Prices, discounts and VAT calculations

## 7.1 Pricing modes

**Catalog mode:** The server loads each active item's fixed VAT-inclusive price. Allowed order discount is 0%, 5% or 10%. Price fields are read-only. Previously saved 20% orders retain their historical totals; editing one requires choosing an allowed rate.

**Manual mode:** The creator can edit each line's VAT-inclusive unit price. The discount is forced to 0%; switching modes clears the preset discount and recalculates the preview. Catalog values remain visible as reference where available. The creator can use the same value as the catalog price or a different positive value.

No arbitrary discount percent, post-payment discount, price editing by a cashier on somebody else's order, or automatic material/dimension calculator is included.

Catalog changes affect newly added lines only. Existing saved lines retain their snapshot unless the eligible order's creator explicitly refreshes the line price. The server verifies catalog price/version when a line is first added to prevent stale-page pricing surprises.

## 7.2 Decimal rules

Use Java `BigDecimal` and PostgreSQL `NUMERIC`, never binary floating-point for money. Monetary inputs have at most two decimal places; quantities have at most three. Unit price and quantity must be positive. Default maximums: 1,000,000.00 SAR per unit, quantity 100,000.000 and order total 100,000,000.00 SAR. Values beyond these limits require a deliberate specification change rather than silent overflow.

Round money using `HALF_UP` to two decimals. Calculations are authoritative on the backend; the frontend receives a computed preview and does not submit trusted totals.

For each line, compute pre-discount gross `L = round(unitGross × quantity, 2)`. Let `S` be the sum of all `L`. Compute whole-order discount `D = round(S × discountRate, 2)`.

Allocate `D` to lines proportionally to `L`: calculate exact shares, floor each share to cents, then distribute remaining cents by largest fractional remainder, with line position as the tie-breaker. This guarantees that allocated line discounts sum exactly to `D`.

For every line: `grossAfterDiscount = L − allocatedDiscount`; `net = round(grossAfterDiscount / 1.15, 2)`; `vat = grossAfterDiscount − net`. Order net and VAT are sums of the corresponding line amounts. Order gross equals net plus VAT and equals `S − D`. Reject any line whose final rounded gross is zero, and reject a zero-value order; tiny positive inputs must not silently create a free sale. Use the same values for order screens, invoices, receipts and reports. Never recalculate order VAT independently in a way that creates a one-cent mismatch.

## 7.3 Worked examples

| Scenario | Before discount | Discount | After discount | Net | VAT |
| --- | --- | --- | --- | --- | --- |
| One line: 115.00 × 2, discount 10% | 230.00 | 23.00 | 207.00 | 180.00 | 27.00 |
| One line: manual price 80.00 × 1 | 80.00 | 0.00 | 80.00 | 69.57 | 10.43 |
| One line: 115.00 × 1, discount 10% | 115.00 | 11.50 | 103.50 | 90.00 | 13.50 |

These are mathematical test fixtures, not proposed selling prices. The 15% rate and inclusive-price policy come from the user's requirements; the calculation rules are internal design choices, not a tax-filing determination.

# 8. Quotations, tax-invoice previews and retained payment records

## 8.1 Legal boundary and appearance

The saved unpaid order has a printable **عرض سعر** (quotation), numbered from its order number. It shows current saved lines and totals, supplier/buyer details and an explicit non-tax quotation footer. It contains no payment-status label and does not issue a financial document or lock the order.

After full payment, the primary printout is **فاتورة ضريبية** for company billing or **فاتورة ضريبية مبسطة** for customer billing. It is built from the immutable payment-time snapshot and shows supplier/buyer identity, order/document number, payment time, itemized prices, discounts, VAT and totals. Starting with `tax-invoice-preview-v2`, its QR scans as readable Arabic invoice text: the full payment-time invoice text when it fits at a legible QR density, or a clearly labelled summary with the key invoice details for longer invoices. This replaces the earlier ZATCA-style TLV QR and is not a ZATCA-compliant QR. Previously issued PDFs retain their original QR. Every printed copy shows the current payment status, including after a refund; the QR reflects the immutable payment-time snapshot rather than a later payment-status stamp.

These are ZATCA-style local previews. They do not contain a ZATCA clearance result, digital stamp, Phase 2 XML, or API reporting. The PDF states that it is an internal copy not cleared by Fatoora. Do not describe it as a compliant or cleared electronic tax invoice until the later integration is implemented and validated. [R06]

## 8.2 Issue action

The current order UI no longer requires or offers the old prepayment invoice issue action before printing. A quotation is available immediately for a saved pending order to a user with document-print permission. It is generated from the current saved version; reject it if the order is changed or paid during PDF preparation.

The older prepayment invoice endpoint and records remain for compatibility with historical data and existing integrations. Their immutable snapshots must not be rewritten to look like quotations or tax-invoice previews.

The payment-time snapshot retains company details, buyer details, ordered lines, totals, paid-at time, cashier display name, template version and logo version. The original stored PDF contains stable payment-time data. The current status is stamped only on an authorized print copy and never changes the retained snapshot or PDF bytes.

If PDF rendering fails after payment, keep the payment and snapshot, show a retryable render error, and render the same retained snapshot. Printing or retrying must not confirm payment again.

## 8.3 Print action

Printing is a read action. It must never alter an order, confirm a payment or allocate another document number.

The order list and detail page offer the quotation while pending payment. After a partial payment, the primary Print action offers that installment's receipt; earlier installment receipts remain available from the order detail. After full payment, including after a later refund, the primary Print action offers the full-order tax-invoice preview. Any earlier invoice and payment receipts remain retained records. Legacy paid receipts are converted to the current tax-invoice print layout from their retained payment snapshots without rewriting those snapshots.

New paid PDFs are generated and cached from the immutable payment snapshot. Return a print copy through an authenticated endpoint, marked with the current payment status on every page. Reprints keep the same document number, but the printed status changes after payment or refund. Browser cancellation, printer failure and multiple copies have no financial effects.

Default print layout: A4 portrait, white background, Arabic RTL, black body text, restrained updated brand colors, repeating table headers, page numbers, and no clipped rows. Multi-page invoices repeat identifying information. Native browser/printer dialogs follow the workstation's own language; the application's custom print screen is Arabic.

## 8.4 Receipt

For each confirmed installment, retain one immutable payment event and receipt snapshot identifying the original order, amount, time and cashier. A partial receipt is labelled **إيصال دفعة جزئية** and shows order total, installment, cumulative paid and remaining balance. It is not a tax invoice. The final installment creates a full-order tax-invoice preview from the original saved order lines and full totals, independent of the last installment amount.

An internal receipt may exist without an older invoice. Reference the order always, and an older invoice only if it existed at payment confirmation. No unpaid receipt is generated. Retain the original payment snapshot after a refund; printed tax-invoice previews show the current status, including مسترد after a refund.

# 9. Payment confirmation and refunds

The cashier selects **تسجيل السداد** on an order with a remaining balance and enters the received amount. The backend locks the original order, rechecks the balance, allocates exact cents between net and VAT, records the payment and immutable receipt, and changes the status to partially paid or paid in the same transaction. The New Order page offers **استكمال سداد طلب سابق** to select an existing partially paid order; this creates no new order or lines. The amount may be no greater than the remaining balance. Omitting the API request body records the full remaining amount for older clients.

The manager selects **تأكيد الاسترداد** only on a paid order. Confirm the full amount and optionally enter a note. The backend records the refund, manager and time, changes status to refunded and preserves the order, payment and documents. No money is transferred by either button; both record actions completed outside the application.

Allow multiple immutable payment events and one immutable receipt for each event on the same order. Their net, VAT and gross sums cannot exceed the order totals and must exactly match them when paid. Duplicate clicks or retries with the same idempotency key cannot create additional events. Concurrent payment/refund/edit/issue attempts lock and recheck the same order row.

There is no payment-unconfirm action, paid-to-pending reversal, refund reversal or partial refund. A mistaken confirmation therefore needs an operational resolution outside the ordinary UI. Do not silently let an administrator mutate event records through a generic edit screen.

# 10. Tasks, ownership and state transitions

## 10.1 Fields and options

A task stores UUID, display number, creator, title, description, condition text, selected application options, attachments, creation/update times, state, optional assigned technician, start/end times, mandatory failure reason when failed and concurrency version.

Title is required, 1–200 characters. Description and conditions are optional, up to 5,000 and 2,000 characters. Failure reason must contain meaningful text, 1–2,000 characters after trimming. Tasks have no order foreign key or financial totals.

Initial application-option labels:

| Code | Arabic label |
| --- | --- |
| CLEAR_ACRYLIC | تطبيق على أكريليك شفاف |
| METAL_BOARD | تطبيق على لوح معدني |
| CUSTOMER_WALL | تطبيق على جدار في موقع العميل |
| VINYL_BOARD | تطبيق على لوح فينيل |
| FOREX | تطبيق على فوركس |
| WHITE_ACRYLIC | تطبيق على أكريليك أبيض |
| BLACK_ACRYLIC | تطبيق على أكريليك أسود |

Preserve the user's “vinyl board” terminology without silently treating it as another material. These options are configurable application seed data; a dedicated option-editor screen is not required by this MVP. Changing their definitions later must not rewrite existing task snapshots.

## 10.2 State machine

```text
CREATED -> IN_PROGRESS -> COMPLETED
                      -> FAILED (reason required)
```

Only the creator with an appropriate permission may edit/delete a Created task, including adding/removing attachments. A technician may atomically claim a Created task; this sets `assigned_technician_id` to the authenticated identity and `started_at` to server time. When two technicians attempt to claim the same task, exactly one succeeds; the other sees **بدأ فني آخر تنفيذ هذه المهمة.**

Only that assigned account with the corresponding execution permission may complete or fail the InProgress task. Completion/failure updates state and end time, but not design content. Once started, employees, cashiers and managers cannot change task specifications. No reverse transition, reassignment, reopening or direct Created-to-Completed/Failed action exists.

A new task can be created manually after a failure. It is a separate record, not a reopening or hidden retry state. Technicians do not upload a completed-work photo in this version; the finished-product mockup was supplied before production.

## 10.3 Ownership and operations

The task queue opens with all permitted task states, ordered by creation time. A collapsed filter card contains search and the five state choices: جديدة, قيد التنفيذ, مكتملة, فاشلة and جميع الحالات (the default). It also offers a personal **مهامي قيد التنفيذ** filter for technicians when the in-progress state is selected. The assignee and start time are visible to readers. Multiple simultaneous active tasks per technician are allowed; capacity limits were not requested.

The application does not prove that a person physically printed the job; it records the authenticated account's declarations. Do not infer production cost, order revenue or customer delivery from task state.

# 11. Attachments and Adobe-format handling

## 11.1 Functional support

Support storage and authenticated download of Adobe-compatible design, image, document, video/audio and project files within the size limit. The server does not need Adobe applications installed and does not open native project formats.

The initial allowlist includes common examples: `pdf, ai, ait, eps, epsf, psd, psb, tif, tiff, jpg, jpeg, png, gif, bmp, webp, svg, heic, heif, dng, raw, cr2, cr3, nef, arw, indd, idml, indt, xd, aep, aepx, aet, prproj, prtl, mogrt, sesx, fla, xfl, obj, mtl, fbx, stl, mp4, mov, avi, mxf, wav, aif, aiff, mp3`.

This is a starter allowlist, not a claim to enumerate every format every Adobe product can support. Keep it configurable in a local deployment file and verify additional actual production formats during acceptance testing. The intended functional promise is opaque storage/download of needed Adobe project formats, not native preview or editing. Additional extension support does not require a database migration.

Scripts, executable installers and macros are not design-file support: deny executable/script payloads such as `exe, dll, bat, cmd, ps1, vbs, js, jsx, jsxbin, msi`. ZIP packaging for linked assets can be enabled as a deliberate local configuration default; never extract archives on the server. An executable renamed as a design file must not pass superficial extension-only validation.

## 11.2 Upload protocol

Upload one file per request, maximum 20,000,000 bytes. Stream to disk, not base64/JSON or a Java heap buffer. Maximum 10 attached files per task. Track temporary uploads by uploader and opaque UUID; a task save can attach only that user's verified temporary files.

At least one attachment has kind `DESIGN`; zero or more have kind `MOCKUP`. Default preview supports safe raster thumbnails such as PNG/JPEG; all other formats use a format icon and download. Apply a decoded-pixel limit (default 20 megapixels), processing timeout and memory limit to thumbnail creation. Larger raster files remain downloadable without a generated preview. In particular, do not render untrusted SVG/HTML or load a native project file into the page. PDF downloading is supported; a controlled preview can be added only after security testing.

Use random storage keys, sanitized original filenames for display/download, file length, MIME classification and SHA-256 checksum. Keep files outside the web root. Force non-preview downloads as attachments with `nosniff`; reject path traversal, null bytes, absolute paths, overlong names and malformed requests. These controls reflect OWASP's upload guidance, while the exact allowlist and limits are project choices. [R07]

For files bound to a saved order item, task detail and authenticated download use the item snapshot as the public filename: `itemName[-widthCm][-lengthCm].extension`, with width before length and absent dimensions omitted. The uploaded extension is retained. Unsafe filename characters are replaced and the item name is shortened to fit the 255-byte UTF-8 filename limit. The original upload name remains stored for provenance, and immutable blobs keep their opaque storage keys. Historical task-wide attachments without an order-item link continue to use their original names because no item can be identified reliably.

## 11.3 File/database consistency

Write to a staging file, validate size/type/checksum, flush, then atomically move to an immutable final storage key. Only after the file is finalized may the database commit a reference to it. A crash before reference creation leaves an orphan that is safe to clean later; a successful API response must not point to a partial upload.

Replacement creates a new key rather than overwriting a blob. On an eligible task deletion or attachment removal, delete database references transactionally and schedule unreferenced-file cleanup. Abandoned temporary uploads expire after 24 hours. Cleanup observes active backup locks and ignores blobs still referenced by another retained object. There is no live restore UI.

The 20 MB (20,000,000-byte) limit is per file, not a quota for the full task or database. Upload concurrency defaults to two active streams globally, with progress and retry feedback. Final task save rechecks Created state, ownership and version; a technician claim that happened during upload must prevent attachment mutation.

# 12. Screens, interactions and visual identity

## 12.1 Screen inventory

| Screen | Main behavior |
| --- | --- |
| تسجيل الدخول | Username/password, Arabic errors, no online authentication, optional sound-activation step after login. |
| الرئيسية | Role-specific totals/queues; no financial widgets for technicians. |
| الطلبات | Search number/name/mobile, status/creator/date filters, server pagination. Scope enforced per user. |
| متابعة المدفوعات | Partially paid orders with customer phone, paid and remaining amounts, and a link to order payment history; manager and cashier accounts have all-order read access. |
| إنشاء طلب / تعديل الطلب | Optional customer fields; catalog line picker, quantity, price mode, permitted discount and calculated VAT summary. |
| تفاصيل الطلب | Frozen or editable content, independent invoice/payment controls, issued/paid/refunded attribution and authorized document actions. |
| المهام | Shared or own-scoped list/board with status, creator, technician, date and application-option filters. |
| إنشاء مهمة / تعديل المهمة | Title, instructions, condition text, application options, design/mockup upload and progress. |
| تفاصيل المهمة | Protected downloads, mockup thumbnails, claim/complete/fail controls and assignee information. |
| التقارير | Manager metrics, explicit date basis, filtered tables/charts, PDF job progress/download. |
| المنتجات والخدمات | Manager list with unit, inclusive price, active/retired state, add/edit/delete where safe. |
| المستخدمون | Create, assign multiple roles, reset password, deactivate; no exposed password hashes. |
| الأدوار والصلاحيات | Permission matrix with Arabic descriptions and protected-manager warnings. |
| إعدادات الشركة | Future-document company details and approved logo assets. |
| حالة النظام | Local health, free-space warning, last successful backup and last restore-test result. No public backup download. |

Default table page size 25, maximum 100. Search is debounced and cancels stale requests. Keep filters in the URL, not as a source of authorization. Confirm destructive and irreversible actions; report conflicts with a refresh option. Do not save fake “success” locally when the server cannot be reached.

## 12.2 Brand precedence and style

Use the **updated Arabic monogram and turquoise/purple identity** from LogoSpecs.pdf, not the older Latin R-style mark from the portfolio. The logo guide describes the merged ر/ت monogram and print-motion concept on page 3, Almarai Bold/Regular typography on page 4, and clear-space/minimum-size rules on page 5. [F02, pp. 3–5]

The full logo must be at least 120 px wide on screens and 35 mm in print. Maintain clear space equivalent to the height of the two ت dots. Do not rotate, stretch, detach the dots or invent alternative logo colors. Use the approved monochrome variant for low-ink documents. [F02, pp. 5–6]

Take the portfolio's restrained premium presentation, hierarchy and service imagery as secondary inspiration, particularly pages 1, 3 and 8. Do not use its old logo, mixed-language marketing copy or old contact information in the application. [F01, pp. 1, 3, 8, 12]

Suggested **UI-only** tokens are dark indigo `#21194D`, turquoise `#4BE0CF`, purple `#AE3FF2`, off-white `#F6F7FB`, text `#20243A` and subtle border `#E3E5EF`. These are approximate design proposals inspired by the uploaded artwork, not published official hexadecimal specifications. Preserve actual logo asset colors rather than recoloring the logo to these tokens.

Use a dark indigo sidebar and header, light content surfaces, generous spacing, unobtrusive borders and limited turquoise/purple highlights. Status badges need Arabic text and icons; color alone is insufficient. Avoid patterned backgrounds behind data, large decorative pictures in operational tables and marketing-style visual clutter.

Bundle Almarai locally from an appropriately licensed source during the application build; never depend on Google Fonts or another network font request at runtime. This documentation package does not distribute font files.

# 13. Manager analytics and report definitions

## 13.1 Required report types

| Report | Fields and measures | Primary filters |
| --- | --- | --- |
| Order register | Number, creator, customer, status, issue flag, gross/net/VAT, discount, dates. | Creation date, status, creator, customer/mobile, number, item, issue state. |
| Current financial position | Pending balance, currently paid amount, refunded amount, non-refunded order value. | Order creation range, creator, item; clearly labelled as current-state metrics. |
| Payment and refund activity | Payment events, refund events, gross collected, refunded, net movement, actor. | Actual event date/time, actor, event type, order. |
| Sales by employee | Created order count/value, issued value, current paid/pending/refunded values, discounts. | Creator, creation/issue date basis, status, item. |
| Products and services | Quantities and allocated net/VAT/gross/discount by snapshotted item/unit. | Item, category, date basis, status, creator. |
| Internal VAT summary | Net and VAT of issued documents; recorded paid/refunded allocations shown separately. | Issue date or payment/refund event date, explicitly chosen. |
| Task overview | Counts by state, creator, material/application option; failed reasons. | Creation/start/finish date basis, state, creator, technician, option. |
| Technician activity | Started/completed/failed counts, active queue, mean/median execution duration. | Technician, actual start/finish dates, outcome. |

Every type has an Arabic PDF export, including active filters, date basis, generation timestamp, generating manager, row count and totals. Reports are internal operational summaries, not statutory VAT returns or profit statements. No “payment method” report exists because methods are not recorded. No task-by-revenue or task-to-order profitability report is possible without a relationship the user explicitly excluded.

## 13.2 Exact measures

Let an order's gross total be its frozen or current saved total after discount, including VAT.

- **Pending balance:** sum gross for pending-payment orders plus the unpaid remainder of partially paid orders. Issued/unissued are separate optional filters, not separate financial statuses.
- **Currently paid:** sum gross for fully paid orders plus collected installments on partially paid orders; refunded orders contribute zero.
- **Current non-refunded order value:** pending balance + currently paid amount. Do not label this “cash received” or “profit.”
- **Recorded refunds:** sum full refund events, displayed separately, never subtracted again from a total already excluding refunded orders.
- **Period gross collections:** sum payment events whose `paid_at` lies within the period, even if later refunded.
- **Period refund outflow:** sum refund events whose `refunded_at` lies within the period.
- **Period net collections:** period gross collections minus period refund outflow. This can be negative.

Example: 115 SAR is confirmed paid in September and refunded in October. September's payment activity remains +115; October's refund activity is −115; the current paid balance becomes zero. A report based only on current order state cannot substitute for these event-date reports.

For invoiced values, distinguish original issued-document totals from the **current non-refunded issued value**. Never remove original invoice history. Refund effects in this app are internal only; official credit/tax treatment belongs to the external compliant system.

Task duration equals end time minus start time for completed/failed tasks; queue wait equals start minus creation. Calculate these independently from financial metrics. A task with multiple application options may appear in multiple option groups; label those counts non-additive and do not inflate the overall distinct task count.

## 13.3 Filtering and export consistency

Every period uses Riyadh local time converted to UTC boundaries, `[start, endExclusive)`. Inclusive end-date UI becomes the following local midnight, preventing records at 23:59:59 from being lost. Avoid browser-time-zone-dependent aggregation.

An item filter on an order-register report selects matching orders and shows whole-order totals; a product report sums only matching lines. Label the difference. Do not join multiple order lines or application options in a way that multiplies an order's total.

Compute report rows and summary totals from the same consistent database snapshot. A requested export fixes filters and an `asOf` time. Export all matching records, not just the visible page. Large detail exports are asynchronous and split into numbered PDFs of at most 2,000 rows per part when necessary; provide a local ZIP containing all parts and a summary manifest, never silently truncate.

PDF rendering concurrency is one. Export artifacts expire after 24 hours, unlike permanent invoice/receipt snapshots. Recheck permissions at export creation and download. Keep generated charts simple and labelled in Arabic; their underlying tables remain available in the report.

# 14. Database specification and integrity rules

## 14.1 Shared conventions

Use `uuid` primary keys for business records, `timestamptz` timestamps, `numeric(16,2)` monetary snapshots, `numeric(12,3)` quantity, `smallint` discount/rate-percent where appropriate and `bigint` business sequences. Use `version bigint` for optimistic concurrency. PostgreSQL stores UTF-8 text; preserve original display values separately from normalized search fields where normalization is needed.

Migration scripts create enums/checks, tables, indexes, permission seeds and initial data. Hibernate uses schema validation only; never `ddl-auto=create` or `update` in the deployed environment. Provide separate migration credentials and limited runtime credentials. The application does not connect as the PostgreSQL superuser.

## 14.2 Core tables

| Table | Principal fields and relations |
| --- | --- |
| `app_user` | id, unique normalized username, Arabic display_name, password_hash, active, must_change_password, auth_version, timestamps, version. |
| `app_role` | id, unique stable code, Arabic name/description, protected flag, version. |
| `permission` | unique key, Arabic name/description, protected scope. Migration-managed. |
| `user_role` | user_id + role_id unique composite key. |
| `role_permission` | role_id + permission_key unique composite key. |
| Spring session tables | Session/attribute tables required by Spring Session JDBC; expire/revoke sessions explicitly. |
| `company_settings` | singleton/versioned current name, CR, VAT number, address, optional contact fields, active_logo_version. |
| `brand_asset` | id/version, filename, media type, checksum and approved image data; no destructive replacement of referenced versions. |
| `catalog_item` | id, Arabic name, product/service kind, category, unit, gross_price nullable only while inactive, active, version, timestamps. |
| `sales_order` | id, unique number_value, customer fields, created_by, status, pricing_mode, discount_pct, totals, timestamps, version. |
| `order_line` | id, order_id, unique position within order, catalog_item_id, name/unit/price snapshots, quantity, note, gross-before/discount/net/VAT/gross-after. |
| `invoice` | id, unique order_id, unique number, issued_by/at, immutable snapshot, template/logo version, rendered_pdf nullable, checksum, render_state. |
| `order_payment` | id, unique order_id, confirmed_by, paid_at, full gross/net/VAT snapshots. |
| `order_refund` | id, unique order_id, unique payment_id, confirmed_by, refunded_at, full amount snapshots, optional note. |
| `receipt` | id, unique payment_id, unique number, immutable snapshot, rendered_pdf nullable, checksum, render_state. |
| `production_task` | id, unique display_number, created_by, title, description, conditions, status, assigned_technician_id, started_at, ended_at, failure_reason, version. |
| `task_application_option` | task_id + option_code, snapshotted Arabic label. |
| `file_object` | id, unique storage_key, original_name, byte_size, MIME classification, sha256, uploader_id, verified_at, created_at. |
| `task_attachment` | task_id, file_id, DESIGN/MOCKUP kind, position; unique pairing. |
| `temporary_upload` | id/token, uploader_id, storage_key, state, size, expiry; removed after attach/cleanup. |
| `domain_event` | increasing event ID, type, entity_id, entity_version, owner/recipient scope, created_at; minimal payload. |
| `document_job` | target document, state, attempts, next_attempt_at, error code, claimed_at; durable retries. |
| `report_job` | requester_id, report type, filter JSON, as_of, state, result metadata, expiry. |
| `maintenance_state` | Singleton durable maintenance lease/token, owner, heartbeat, phase and expiry; gates business writes and survives an app restart. |
| `idempotency_record` | user, operation, key, request_hash, resource_id, result code; unique composite key and expiry. |

Store small generated invoice/receipt PDFs in PostgreSQL `bytea` for transactional provenance and straightforward backup; store large design files on disk. Immutable snapshots are the authority when a PDF is still pending. Transient report artifacts may use a separate host directory excluded from long-term backup.

The schema deliberately has **no order-task foreign key**. Do not infer linkage through equal titles, phone numbers or creator IDs.

## 14.3 Constraints

Enforce status vocabularies; positive quantities/prices; permitted discount values; manual mode implies zero preset discount; totals equal sum of stored lines; phone is null or valid; and document/payment/refund uniqueness. Store tax rate snapshots with lines so a future version cannot reinterpret old records.

Created tasks require null assignee/start/end/failure fields. InProgress tasks require assignee and start, but no end/failure. Completed tasks require assignee/start/end and no failure reason. Failed tasks require assignee/start/end and a nonblank reason. Ending time cannot precede start time.

Pending orders have no payments/refunds; partially paid orders have payments below the order total; paid orders have installment sums exactly equal to the order totals and no refund. Each payment has one receipt. Cross-table invariants are enforced by service transactions and deferred database constraint triggers. Restrict direct writes to document snapshots and payment/refund rows; allow only authorized initial insert and permitted renderer-cache updates.

Use a database guard on commercial order fields so issued or non-pending orders cannot be modified/deleted by an overlooked endpoint. Task guards similarly prohibit content edits/deletion after Created. Migration/recovery credentials are not application credentials and are kept outside the web UI.

## 14.4 Indexes and concurrency

Index orders on `(created_at, id)`, `(created_by, created_at)`, `(status, created_at)`, mobile and unique business number; index lines by catalog item/order; payments by paid_at/actor; refunds by refunded_at/actor. Index tasks on `(status, created_at)`, `(created_by, created_at)`, `(assigned_technician_id, status)` and end time. Index job/event queues by state/time and event ID.

Lock the relevant order for issuance/payment/refund and the relevant task for claim/close operations. Optimistic version checks reject stale edits with HTTP 409. Use atomic guarded updates for technician claims. All durable business notifications are inserted into `domain_event` in the same transaction as the change, then delivered after commit.

Retries must be safe after a timeout: a client that did not receive a response cannot assume its transaction failed. Unique business constraints plus an idempotency key prevent duplicate orders, payments, refunds and documents. Persist idempotency keys for at least 24 hours; lifecycle/uniqueness guards remain after key expiry.

# 15. API contract

## 15.1 Common conventions

Prefix business APIs with `/api/v1`. Use same-origin HTTPS and authenticated session cookies. Technical JSON property names and status constants may be English; every display label and `message` must be Arabic. Client-calculated totals, actor IDs, status transitions and permissions are never trusted.

Money is serialized as decimal strings, such as `"207.00"`; quantities as decimal strings, such as `"2.000"`; business order numbers as eight-character strings. Timestamps are ISO 8601 UTC. Paginated responses contain `items`, `page`, `size` and `totalElements`. Filters use an explicit allowed-field list; sort values cannot become raw SQL.

Use `Idempotency-Key` for create/issue/payment/refund/start/close commands. A reused key with a different payload returns 409. Use `If-Match`/version for editable entities. CSRF protection applies to all state-changing browser requests, including multipart upload. Spring Security's documentation covers the session/SPA CSRF mechanics; integrate and test them rather than disabling protection. [R08]

## 15.2 Endpoint inventory

| Method and path | Purpose and guard |
| --- | --- |
| `GET /auth/csrf` | Obtain token before login/mutation. |
| `POST /auth/login` | Session creation; Arabic generic failure. |
| `POST /auth/logout` | Revoke current session. |
| `GET /auth/me` | Own identity, effective permissions, UI labels. |
| `POST /auth/change-password` | Current-password verification except forced-reset flow. |
| `GET /catalog/items` | Active selectable catalog; manage view includes inactive. |
| `POST /orders/preview` | Authoritative calculation without saving or allocating a number. |
| `GET /orders` | Filtered, server-scoped list. |
| `POST /orders` | Create own pending order. |
| `GET /orders/{id}` | Authorized detail, action availability and reason labels. |
| `PUT /orders/{id}` | Eligible own order only; version required. |
| `DELETE /orders/{id}` | Eligible own order only; version required. |
| `GET /orders/{id}/quotation/pdf` | Authorized saved unpaid quotation; no financial side effect. |
| `POST /orders/{id}/invoice` | Issue once; own/all issue grant; not refunded. |
| `POST /orders/{id}/payment` | Full confirmation; pending only; cashier permission. |
| `POST /orders/{id}/refund` | Full refund; paid only; manager membership and grant. |
| `GET /invoices/{id}/pdf` | Existing authorized PDF; no issuance side effect. |
| `GET /receipts/{id}/pdf` | Authorized partial-payment receipt or final full-order tax-invoice preview from a retained payment snapshot, with current payment status; no payment side effect. |
| `GET /tasks` | All or own scope based on permissions. |
| `POST /tasks` | Create with verified temporary attachment IDs. |
| `GET /tasks/{id}` | Authorized details/attachments. |
| `PUT /tasks/{id}` | Own Created task only; version required. |
| `DELETE /tasks/{id}` | Own Created task only; version required. |
| `POST /tasks/{id}/start` | Atomically claim Created task as actor. |
| `POST /tasks/{id}/complete` | Assigned actor, InProgress only. |
| `POST /tasks/{id}/fail` | Assigned actor, InProgress, nonblank reason. |
| `POST /uploads` | Single streamed temporary file; authenticated creator-capable account. |
| `DELETE /uploads/{id}` | Delete own unconsumed temporary upload. |
| `GET /files/{id}/download` | Check access through the parent task, never public by path. |
| `GET /events` | Authorized SSE stream. |
| `GET /reports/{type}` | Manager-only filters, summaries and paginated rows. |
| `POST /report-jobs` | Manager PDF export with fixed filters. |
| `GET /report-jobs/{id}` | Authorized job state/progress. |
| `GET /report-jobs/{id}/download` | Authorized completed PDF or multi-part ZIP. |
| `GET/POST /admin/users` | Manager list/create. |
| `PATCH/DELETE /admin/users/{id}` | Manager edit/deactivate or delete unused identity. |
| `POST /admin/users/{id}/reset-password` | Generate one-time local credential; revoke sessions. |
| `GET/POST /admin/roles` | Manager list/create. |
| `PUT/DELETE /admin/roles/{id}` | Manager edit/grants/delete with protected-role guards. |
| `GET /admin/permissions` | Read implemented permission catalog. |
| `POST/PUT/DELETE /admin/catalog/items[/{id}]` | Manager catalog changes; retire referenced entries. |
| `GET/PUT /admin/company` | Current company settings, not old snapshots. |
| `POST /admin/brand-assets` | Approved raster/logo upload; retain referenced historical asset versions. |
| `GET /admin/operations` | Local health/backup metadata without secrets. |

`/auth/...` in the table is relative to `/api/v1`. Liveness/readiness endpoints are internal container endpoints, not general public diagnostics. No public endpoint can restore a database, run a shell or delete a Docker volume. Supply a generated OpenAPI document as an implementation deliverable and verify it against these rules.

## 15.3 Example payloads

```json
{
  "customerName": "عميل تجريبي",
  "customerPhone": "0512345678",
  "pricingMode": "CATALOG",
  "discountPercent": 10,
  "items": [
    {"catalogItemId": "<uuid>", "quantity": "2.000", "note": "مقاس متفق عليه"}
  ]
}
```

In manual mode, each line also supplies `unitPriceGross`; `discountPercent` must be 0. The server ignores/rejects client-supplied totals and creator IDs.

```json
{
  "title": "طباعة ملصق واجهة",
  "description": "يرجى مطابقة ملف التصميم المرفق.",
  "conditions": "عدم قص الحواف قبل مراجعة المقاس.",
  "applicationOptions": ["CLEAR_ACRYLIC"],
  "attachments": [
    {"uploadId": "<uuid>", "kind": "DESIGN"},
    {"uploadId": "<uuid>", "kind": "MOCKUP"}
  ]
}
```

Arabic error format:

```json
{
  "code": "ORDER_LOCKED",
  "message": "لا يمكن تعديل الطلب بعد إصدار الفاتورة أو تأكيد السداد.",
  "fieldErrors": {},
  "requestId": "<opaque-id>"
}
```

Expected statuses: 200/201 successful read/create; 202 queued document/report; 204 successful deletion/logout; 400 malformed input; 401 unauthenticated; 403 unauthorized; 404 missing or inaccessible entity; 409 conflict/invalid state; 413 file too large; 415 unsupported format; 422 business validation; 429 throttled; 503 local maintenance or temporary dependency failure. The exact 400/422 split must be uniform, not framework-dependent English defaults.

# 16. Live updates and sound notifications

Use one SSE connection per active browser tab or a coordinated leader tab. Events contain opaque entity ID, event ID, new version/type and only minimal permitted metadata. The frontend invalidates/refetches authorized queries; it does not trust an event as a full financial record.

Deliver new-task notifications to technicians; task completion/failure to its creator; order-payment/refund changes to relevant authorized viewers; and silent list refreshes to other authorized users. Managers and cashiers may enable relevant financial sounds, but avoid broadcasting every event loudly on all PCs. Six-second task sounds are enabled by default for technicians on task creation and for creators on their own task completion/failure; task updates and starts remain silent. Browser playback restrictions still apply.

Browsers can block audible autoplay until a user interaction. Provide **تفعيل التنبيهات الصوتية** and a test-sound action after login; show a visible warning when sound is blocked. Sound cannot be guaranteed when the tab/browser is closed, suspended, muted or logged out. No external push notification service is part of the design. [R09]

Emit heartbeats about every 20 seconds, disable proxy buffering for SSE, set a suitable long read timeout and reconnect with bounded backoff. Persist a last-seen event ID; replay permitted events after reconnect, deduplicate sounds, and refresh lists after a replay gap. Keep event records for seven days as an operational delivery queue, not as a comprehensive audit-history feature. A reconnected old backlog triggers one summary notification instead of many sounds.

Use lightweight polling every 15 seconds only as an SSE failure fallback. Reject expired sessions and clear cached data on logout/revocation. Event traffic must never extend an idle session indefinitely or disclose order amounts to technicians.

# 17. Security and offline behavior

## 17.1 Network and authentication

Expose only the web service's HTTPS port on the host's LAN address. PostgreSQL and backend ports have no LAN port mappings. Windows Firewall allows the chosen port on the intended private LAN subnet only; no router port forwarding or public DNS is required. Authentication is required even from the host PC.

Install a locally issued CA certificate in the approved client trust stores and issue a certificate containing the host's reserved LAN IP/name. Certificate generation and renewal are local; do not use an online ACME dependency. Protect the CA private key and recovery material with restrictive host permissions, never mount the CA signing key into the web application.

Use a strong password hash (for example BCrypt with a tested cost), generic Arabic login errors, per-user/IP throttling and no embedded default password. Bootstrap one manager using a one-time local setup credential that expires after initial configuration. New/reset passwords must be changed on first use. No online account recovery is necessary; a manager handles resets locally.

Default session policy: 60-minute inactivity timeout and 12-hour absolute lifetime. Session cookies are HttpOnly, Secure and SameSite=Lax. Rotate the session at login and revoke on logout/password reset/role changes. Normal human API use renews inactivity; notification heartbeats do not. Apply CSRF checks, same-origin requests, strict content-security policy and escaped text rendering.

## 17.2 Deployment isolation

Run app/web as non-root where supported, drop unnecessary capabilities, do not run privileged containers, use read-only application images with explicit writable/temp directories, and never mount the Docker socket. Keep secrets outside source control in host-protected secret files. Redact passwords/session tokens and unnecessary customer data from logs.

Validate input and object access at service boundaries. Protect server-rendered PDF templates against injection and arbitrary URL fetching: use escaped trusted templates, block all external network requests in the renderer and load only approved local assets. Time-limit and serialize render work. Native Adobe files are stored, not executed.

Use the host as the authoritative time source and check its clock during maintenance. With no Internet time dependency, clock drift or a backwards adjustment must be surfaced rather than silently rewriting historical timestamps. Keep application logs local with rotation; default 10 MB per file, three retained files per service. Minimal actor/time metadata for issue, payment, refund and task outcome is required business provenance. A generic edit-history/recycle-bin module is not added.

## 17.3 Offline operation

Package every required runtime component locally: built JavaScript/CSS, Arabic fonts, icons, notification sounds, Java runtime, JDBC driver, migrations, templates, Chromium, Nginx, PostgreSQL and backup tooling. Production startup must not run `npm install`, Maven downloads, image pulls, online license checks in the app, external analytics or remote font loading.

Use an offline release bundle prepared on a connected build machine and transferred locally. The running app must operate after the WAN cable is disconnected while the LAN remains working. Operating-system/package maintenance is a separate planned activity, not a live business-operation dependency.

If the local server is down, clients cannot create orders, confirm payment, issue documents or complete tasks. Disable mutations, show an Arabic connection banner and preserve only unsaved form text in memory where safe. Do not implement offline transaction queues that could later duplicate financial actions. No PWA service worker is required.

# 18. Host deployment and resource budget

## 18.1 Target and support gate

Target host: iMac17,1 running Windows 10. Previously supplied hardware: 3.3 GHz quad-core Intel Core i5 and 24 GB RAM; internal storage type/free capacity and exact Windows/Docker builds remain unverified. This is the selected deployment target, not a verified production installation.

Docker's published Windows requirements list WSL 2.1.5+, supported Windows editions/builds, virtualization and memory prerequisites, and tie support to Microsoft's servicing timeline. Windows 10 Home/Pro normal support ended on 14 October 2025; exact edition, servicing coverage and Docker compatibility must therefore be checked on this machine before deployment. Do not assume ESU or that an old installer establishes supported operation. [R10–R11]

Record `winver`, `wsl --version`, Docker/Compose versions, CPU virtualization status, free storage, boot method and a Linux-container smoke test in the release checklist. Do not change the user's host or move to cloud without authorization. A failed WSL/virtualization test is a deployment blocker, not something the application architecture can fix.

## 18.2 Resource targets, not a 20% guarantee

Twenty percent of 24 GB is 4.8 GB. Start with a **4 GB WSL memory cap** and two logical processors, leaving headroom for Docker Desktop's Windows processes. A WSL processor count is not a CPU-percentage limit, and container CPU quotas do not include all virtualization/host overhead. These are budget controls, not a guarantee that total Windows CPU/RAM usage stays at exactly 20%. Microsoft's WSL configuration exposes memory and processor settings. [R12]

```ini
[wsl2]
memory=4GB
processors=2
swap=1GB
```

Proposed container memory ceilings: app 1,792 MiB including PDF worker, database 768 MiB, web 128 MiB; maintenance process about 256 MiB while running. Leave WSL/kernel/filesystem-cache headroom. Start Java heap at `-Xms128m -Xmx512m`; its native memory and Chromium are additional. Stream files; never load a 20 MB upload into a heap byte array.

Start PostgreSQL with a small connection pool (application maximum 10), `max_connections=40`, `shared_buffers=128MB`, conservative `work_mem` and a bounded maintenance budget. These are tuning starting points to load-test, not universal performance claims. Keep `fsync`, `synchronous_commit` and `full_page_writes` enabled.

Optional initial per-service CPU ceilings are app 0.45, database 0.20 and web 0.05 CPU units, approximately 0.70 of one logical CPU in aggregate before overhead. These may be too restrictive during PDF/backup work; test latency before freezing them. On a four-logical-CPU system they aim below 20% aggregate application CPU, but not total host overhead. Do not trade data durability for a resource target.

## 18.3 Compose and host storage contract

Production Compose must have pinned images, health checks, restart policy `unless-stopped`, explicit secrets, no source-code bind mounts and no dev servers. Wait for PostgreSQL readiness and successful migrations before declaring the app ready; Compose distinguishes container creation from dependency readiness. [R13]

| Resource | Placement |
| --- | --- |
| PostgreSQL live data | External named volume `rowad_pgdata`, Linux filesystem managed by Docker. |
| Task files | Host directory `C:\RowadData\uploads`, mounted only where required. |
| Report temp files | `C:\RowadData\reports-temp`, expiry cleanup. |
| Configuration/secrets | `C:\RowadData\config` and protected `C:\RowadData\secrets`. |
| Deployment bundle | `C:\RowadApp\releases\<version>` and selected current release. |
| Backup repository | Actual local Desktop directory + `نسخ_رواد_الاحتياطية`. |
| Backup staging | `C:\RowadData\backup-staging`, separate from repository. |

Do not put live PostgreSQL files in a Windows Desktop bind mount merely for convenience. Docker volumes persist independently of containers; deleting an external volume or resetting Docker's data can still destroy live database data. [R14]

Resolve the Desktop path with Windows Known Folder APIs, not a guessed English folder name. Check that it is a genuinely local location, not redirected to OneDrive or another cloud-sync service. If redirected, establish a local Desktop backup location before release rather than silently violating the no-cloud requirement.

## 18.4 Startup and 24/7 operation

Disable host sleep/hibernation during service operation, reserve its LAN IP, and use a dedicated Windows hosting account with the session locked rather than routinely signed out. Keep installation secrets inaccessible to normal client users.

Docker Desktop provides a start-on-sign-in setting. Container restart policies only help once the Docker engine is running; they do not establish guaranteed unattended startup before Windows login. [R15]

The default recovery runbook therefore includes logging into the host after a reboot, starting/verifying Docker Desktop, and running the idempotent local start script. A host scheduled task may automate checks/startup within that user session, but boot-without-login behavior must be tested explicitly. Do not silently configure password-based Windows auto-logon or claim unattended boot is solved by Compose alone.

# 19. Persistence, daily backup and recovery

## 19.1 Durability boundaries

For committed database transactions, keep PostgreSQL WAL durability settings enabled and return success only after commit. PostgreSQL documents the role of `fsync`, `synchronous_commit` and `full_page_writes` in crash safety. [R16]

However, no single-PC design can guarantee permanent immunity from power loss, failed storage, controller write-cache behavior, filesystem corruption, malicious deletion or theft. Filesystem/virtualization flush behavior must be tested on the actual host. A UPS and a second physical copy would reduce additional risks, but they are not included in the user's same-PC-only baseline.

The agreed backup folder protects against loss of containers/volumes when the host disk and backup repository remain intact. It does **not** protect against failure of that same disk or loss of the whole PC. This is an accepted architecture limitation, not a reason to omit the requested backup.

## 19.2 Backup contents and format

Back up PostgreSQL with a custom-format `pg_dump`, not by copying the live database directory. PostgreSQL SQL dumps provide a consistent database snapshot; separate files still need coordination. [R17]

One recoverable backup generation contains: database dump, complete referenced task-file set, company/logo/template data, version/migration manifest, encrypted protected configuration necessary for restoration, and instructions locating the offline release/image bundle. Invoice/receipt PDFs stored in the database are included in the dump. Temporary uploads, transient reports, caches and ordinary logs need not be retained.

Use a **local restic repository** inside the Desktop backup folder. Restic's snapshots and deduplication avoid writing another full copy of unchanged design files every day; periodic repository checking is supported. The schedule, retention and directory choices here are project defaults. [R18–R19]

The repository password must be available to the backup account from a protected host secret file and recorded in a separately controlled recovery record. It must not exist only inside a deleted container or only inside the encrypted repository it unlocks. Restrict Desktop repository access to the host administrator/backup account. A password on the same PC is not protection against compromise of that administrator.

## 19.3 Daily procedure

At 03:00 Asia/Riyadh, the Windows scheduled task obtains a host mutex, verifies Docker/database health, checks free space and ensures no other backup/restore is running. A missed scheduled run is attempted when the hosting session becomes available; failures are never reported as success.

Enter application maintenance mode for business writes using a durable lease checked at startup and before mutations. Invoke maintenance controls through an authenticated container-local management channel that is not routed through the LAN web proxy. Stop file cleanup and background writes, wait for in-flight mutations/uploads to drain, and keep existing read screens usable. Generate the database dump to a stable staging path using matching-major client tools. Validate the command exit status and list the dump contents with `pg_restore --list` as an initial sanity check.

Snapshot the dump, finalized uploads and required config/recovery manifest into the local restic repository while the write barrier is held. Include a manifest with backup time, application version, database major/schema version, file count and checksums/reference validation. Only then release maintenance in a `finally` path. The initial full backup can take materially longer than subsequent incremental runs; measure the actual write-pause window.

A failed or interrupted file scan is not a consistent completed generation; it must not replace the last verified recovery point. Only mark the generation successful after every required component is present and restic returns success. Leave the previous good snapshot intact after any failure. Use a maintenance heartbeat/watchdog: stale maintenance blocks clear only through a controlled recovery path that confirms no backup process is still reading, so a crashed script neither freezes the app indefinitely nor releases a live consistency barrier.

Retain 14 daily, 8 weekly and 12 monthly snapshots. Apply retention only after a verified successful new snapshot. Run repository integrity checks weekly and a full restore drill monthly. Pruning must not run concurrently with backup or restore. The host script records a plain local status manifest; the manager UI reads a sanitized summary. If the app itself is down, host logs still expose the failure.

## 19.4 Recovery objectives

**Process/container failure with intact storage:** recover committed database records and finalized referenced files from live storage; partial operations must not appear as successful business actions. **Deleted database volume with intact backups:** restore to the latest successful consistent backup. With one successful daily run, data-loss exposure can approach 24 hours; failed jobs make it longer. Show actual backup age and warn after 26 hours.

Initial recovery-time target is within two hours after Docker is operational and a valid backup is available, measured with realistic file volume. This is a test target, not a promise on unmeasured hardware. Host disk failure has no recoverability guarantee under a same-disk-only backup policy.

## 19.5 Restore runbook

Stop incoming writes and preserve surviving live data before changing anything. Select a known-good snapshot and verify repository/password availability. Restore into a new staging directory, not over the only copy. Load the matching offline Docker images, create a new database volume, initialize required database roles, restore the dump and restore task files/config with correct permissions.

Start in restricted verification mode. Validate schema version, record counts, financial invariants, sample documents, attachment checksums, user-role assignments and a manager login. Reconcile all number sequences, including any numbers allocated after the restored snapshot that can be verified from surviving records. If the high-water mark is unknown, do not silently resume at the old sequence value; require an explicit recovery allocation decision that prevents reuse of known issued numbers.

Only after checks pass, reopen LAN access and test a new order, invoice, payment, task and PDF. Record the restored snapshot/time and acknowledge the recovered cut-off to the manager. Never run migrations from an incompatible new release against the only restored copy without an additional snapshot.

## 19.6 Storage growth

At 50 tasks/day and two 20 MB files per task, the illustrative upper-bound intake is **2 GB/day**, about **60 GB per 30 days** before backups. Ten maximum-size files per task would be 10 GB/day. These are capacity scenarios, not predictions of actual file sizes.

Deduplication helps only when content repeats; compressed Adobe files can remain large. Do not promise indefinite retention on an unknown disk. Track storage usage and warn at 80%/90%. Refuse new uploads before exhausting the host or database reserve, without deleting existing business records. The user did not approve automatic deletion of historical production files; retain referenced files until an explicit retention policy is adopted.

# 20. Nonfunctional requirements

| ID | Requirement / acceptance target |
| --- | --- |
| NFR01 | All custom UI, errors, notifications, printed business text and report labels are Arabic; no language switch. |
| NFR02 | Entire business workflow works with WAN disconnected and LAN available, including PDF generation and backup. |
| NFR03 | Test 10 simultaneous authenticated users against at least 36,500 orders and 18,250 tasks. |
| NFR04 | Ordinary list/detail operations target p95 below 1 second; ordinary mutations below 2 seconds on the measured host, excluding file transfer/PDF jobs. |
| NFR05 | New events become visible within 2 seconds under normal LAN load; sound follows after browser activation. |
| NFR06 | A 20 MB file succeeds; 20,000,001 bytes is rejected cleanly without heap growth proportional to all concurrent uploads. |
| NFR07 | Small invoice PDF target below 10 seconds with one renderer; large reports queued with progress. |
| NFR08 | Issued/paid order content, closed task content and payment/refund events cannot be changed through UI or API. |
| NFR09 | Repeated/concurrent commands cannot double-pay, double-refund, double-issue or assign two technicians. |
| NFR10 | Removing containers alone preserves data; a destructive test on disposable volumes proves recovery from the Desktop backup. |
| NFR11 | Backup success requires a coherent DB/file set and an actual restore test, not just a nonempty ZIP. |
| NFR12 | Resource measurements include WSL, Docker Desktop overhead, app, DB, renderer and backup; 20% is a target, not a guarantee. |
| NFR13 | Arabic PDF glyphs are joined correctly, text is searchable, numeric identifiers remain legible and no table content is clipped. |
| NFR14 | No unauthenticated access to tasks, files, reports, documents, backend diagnostics or database ports from the LAN. |
| NFR15 | No data loss is described as impossible; recovery boundaries and last successful backup time are visible. |

Performance failures trigger profiling and agreed tuning, not silent weakening of security/durability or removal of requested features.

# 21. Acceptance tests

## 21.1 Business and financial tests

| ID | Test and required outcome |
| --- | --- |
| AT01 | Create first order on clean install: number is exactly 00000000 and status is بانتظار السداد. |
| AT02 | Create orders concurrently: every committed number is unique; deleted/failed allocations are not reused. |
| AT03 | Reach configured sequence maximum in a test database: the next create fails in Arabic, existing data remains available. |
| AT04 | Missing customer name/mobile and malformed mobile fail; Arabic digit input normalizes to valid ten-digit format. |
| AT05 | Multiple catalog lines and decimal quantities produce server-calculated totals. |
| AT06 | 115 × 2 with 10% discount gives 207 total, 180 net, 27 VAT; frontend/PDF/report match. |
| AT07 | Validate 0/5/10/20 discounts; reject 7%, negative values and manual mode plus preset discount. |
| AT08 | Exercise rounding-cent allocation across many lines; allocated discounts and VAT totals reconcile exactly. |
| AT09 | Creator can edit/delete pending unissued order; another employee and cashier cannot edit/delete it. |
| AT10 | Save an unpaid order and print its quotation immediately: no invoice/payment is created, no status appears, and printing does not lock the order. |
| AT11 | Confirm payment before issuance: order locks, each installment has a receipt, and later legacy invoice issuance is rejected. |
| AT12 | Print/cancel/reprint repeatedly: document number and financial totals remain unchanged; paid tax-invoice previews show the current paid or refunded status. |
| AT13 | Two issue clicks/network retry create exactly one invoice. Renderer failure leaves the issued snapshot locked and retryable. |
| AT14 | Confirm the same installment twice with one key: exactly one payment and receipt. Different concurrent keys cannot overpay the balance. |
| AT14a | Record multiple installments on one order number without creating lines; each payment has a receipt, the intermediate state is partially paid, and final payment produces a full-order tax-invoice preview. |
| AT15 | Non-manager refund attempt fails, even when calling the endpoint directly. |
| AT16 | Manager full refund preserves all records; current paid amount becomes zero; repeat refund fails/no-ops safely. |
| AT17 | September payment and October refund preserve +115 and −115 in their respective period reports. |
| AT18 | Catalog/name/logo/address changes do not alter issued documents or previously saved line snapshots. |
| AT19 | Refunded order cannot be edited, deleted, paid again or newly invoiced when no original invoice existed. |

## 21.2 Tasks and access tests

| ID | Test and required outcome |
| --- | --- |
| AT20 | Create tasks only from saved items in one own partially or fully paid order; each item can be claimed once. |
| AT21 | Save all seven application options and free-text conditions; labels persist exactly. |
| AT22 | Task must have at least one design; optional mockup represents final expected appearance. |
| AT23 | Owner can edit/delete Created task; another creator cannot. Cashier can read every task. |
| AT24 | Two technicians claim concurrently: one succeeds; the loser receives an Arabic conflict. |
| AT25 | Once claimed, creator cannot edit/delete/add/remove attachments via UI or direct API. |
| AT26 | Only assigned technician can complete/fail; another technician and manager alone cannot. |
| AT27 | Blank failure reason is rejected; nonblank reason persists and task becomes terminal Failed. |
| AT28 | No reverse/reopen/reassign/Created-to-completed transition exists. |
| AT29 | Manager+employee union grants creation/own edits but does not bypass locks or other users' ownership. |
| AT30 | Technician cannot read orders, financial widgets, manager reports or financial SSE payloads. |
| AT31 | Last-manager removal is blocked under concurrent role/user changes. |
| AT32 | Password reset, deactivation and role removal revoke sessions; referenced identities/items retain historical attribution. |

## 21.3 Files, reports, offline and resilience tests

| ID | Test and required outcome |
| --- | --- |
| AT33 | Upload agreed Adobe sample formats at/below 20 MB; download checksums match originals. |
| AT34 | Oversized, traversal, disguised executable and forbidden active-content upload attempts are rejected safely. |
| AT35 | Interrupted upload never appears as a valid design; abandoned staging file is eventually cleaned. |
| AT36 | Unauthorized user cannot download a guessed file/document/report UUID. |
| AT37 | Every manager report exports all filtered records, not only current page; large export parts reconcile with totals. |
| AT38 | Report snapshot remains internally consistent while other users confirm/refund orders. |
| AT39 | Multi-option task and multi-line order joins do not multiply distinct totals. |
| AT40 | All custom English UI/error/default component labels are absent; RTL, Arabic font and PDF layout pass manual inspection. |
| AT41 | Create a task from another PC: the technician hears one six-second sound by default; the creator hears completion, while updates and reconnects stay silent. |
| AT42 | Disconnect WAN only: log in, create/issue/pay/refund, process task, export PDF and back up successfully. |
| AT43 | Stop backend or disconnect LAN: writes report failure/pending uncertainty correctly, never false success; retries are idempotent. |
| AT44 | Restart containers with intact storage: committed records and files remain. |
| AT45 | On disposable test data, delete containers/DB volume and restore from Desktop backup; verify counts, hashes, documents and new numbering. |
| AT46 | Interrupt backup: previous good backup remains usable; failed run is not marked successful; maintenance recovers safely. |
| AT47 | Simulate low disk space: reject new uploads before reserve exhaustion and show Arabic warning without deleting business records. |
| AT48 | Cold-reboot host and follow the documented login/engine-start procedure; measure downtime rather than assuming automatic recovery. |
| AT49 | Load 10 users and realistic historical data; measure ordinary requests, PDF/backup peaks and total host resource use. |
| AT50 | Controlled crash test on a disposable environment: no partial payment/refund/claim state; validate committed DB data and attachment references. |

Never perform destructive storage or power-loss tests on the sole production copy.

# 22. Implementation plan and repository structure

## 22.1 Build sequence

**Stage 1 — Foundation:** verify host compatibility; create repo and offline build/release process; Docker networks/volumes; migrations; Arabic shell; login and protected role management. Complete last-manager/ownership tests before adding privileged actions.

**Stage 2 — Orders and catalog:** seed inactive catalog; implement pricing service and deterministic tests; order editing guards, sequences, list filters and role-scoped access.

**Stage 3 — Documents and financial state:** immutable snapshots, separate issue/print, installment and full-payment transactions, full refund transactions, receipts, renderer retries and period-event reporting tests.

**Stage 4 — Tasks and files:** secure streamed uploads, shared queue, atomic technician claim, terminal outcomes, mockups, conditions/options and access tests.

**Stage 5 — Analytics and notifications:** consistent filtered reports, Arabic PDF exports, SSE replay/deduplication, sound activation and visibility controls.

**Stage 6 — Recovery and release:** local daily backup/retention/status, offline recovery bundle, restore drill, WAN-disconnected test, Arabic visual checks, 10-user load tests and operator training.

Deliver vertical slices with automated acceptance tests. Do not deploy financial actions before their concurrency and immutability tests pass.

## 22.2 Proposed repository

```text
rowad/
  docs/                 knowledge base, decisions, acceptance tests, OpenAPI
  frontend/
    src/app/            routing, session, RTL layout
    src/features/       orders, tasks, catalog, admin, reports
    src/shared/         Arabic labels, forms, money display, local assets
  backend/
    src/main/java/.../  identity, catalog, orders, documents, payments,
                        tasks, reporting, notifications, operations
    src/main/resources/db/migration/
    src/test/            unit, transaction and authorization tests
  deployment/
    compose.yaml        production definition, no dev servers
    nginx/              TLS, API/SSE and static-file configuration
    scripts/            setup.ps1, start.ps1, backup.ps1, restore.ps1
    templates/          local config examples, no real secrets
  tests/e2e/            Arabic UI and browser concurrency tests
  release/              manifest template and offline packaging instructions
```

Backend integration tests use real PostgreSQL in a disposable test environment, not a substitute with different locking/decimal behavior. Browser tests use multiple independent logged-in sessions to verify cross-role boundaries and races.

Release deliverables include source, lockfiles, tested container images, migration scripts, initial seeds, OpenAPI, operator instructions, backup/restore scripts, Arabic business-document templates and acceptance evidence. This knowledge-base package describes these deliverables; it does not pretend to contain their finished implementation.

# 23. Initial product and service catalog

The portfolio's services page lists banners, cladding façades, illuminated letters, sticker printing, vehicle stickers, stands, flags, paper printing, guidance signs, apparel printing, acrylic awards, stamps, desk items and crystal awards. Later pages show visual identity and promotional products. Those are source-derived starting categories. [F01, pp. 3, 8–10]

The additional generic print services below are explicitly proposed seed data. Names/units remain editable by the manager. **No selling prices have been invented.** Every starter record has `priceGross=null` and `active=false` until configured.

| ID | Arabic product/service | Unit | Basis |
| --- | --- | --- | --- |
| P001 | طباعة بنر | متر مربع | Portfolio |
| P002 | واجهات كلادينج | متر مربع | Portfolio |
| P003 | حروف بارزة مضيئة | قطعة | Portfolio |
| P004 | طباعة استيكرات | متر مربع | Portfolio |
| P005 | تركيب استيكر سيارات | خدمة | Portfolio |
| P006 | تصنيع ستاندات | قطعة | Portfolio |
| P007 | طباعة أعلام | قطعة | Portfolio |
| P008 | مطبوعات ورقية | قطعة | Portfolio |
| P009 | لوحات إرشادية | قطعة | Portfolio |
| P010 | طباعة تيشيرتات وملبوسات | قطعة | Portfolio |
| P011 | تصنيع دروع أكريليك | قطعة | Portfolio |
| P012 | طباعة أختام | قطعة | Portfolio |
| P013 | قواعد مكتب | قطعة | Portfolio |
| P014 | دروع كريستال | قطعة | Portfolio |
| P015 | تصميم هوية بصرية | خدمة | Portfolio |
| P016 | طباعة منتجات دعائية | قطعة | Portfolio |
| P017 | طباعة فلكس | متر مربع | Proposed general addition |
| P018 | طباعة استيكر شفاف | متر مربع | Proposed general addition |
| P019 | طباعة استيكر أرضيات | متر مربع | Proposed general addition |
| P020 | طباعة كانفاس | متر مربع | Proposed general addition |
| P021 | طباعة مباشرة على أكريليك | متر مربع | Proposed general addition |
| P022 | طباعة مباشرة على فوركس | متر مربع | Proposed general addition |
| P023 | طباعة بوسترات | قطعة | Proposed general addition |
| P024 | رول أب | قطعة | Proposed general addition |
| P025 | قص استيكر | متر مربع | Proposed general addition |
| P026 | قص وحفر ليزر | خدمة | Proposed general addition |
| P027 | تصميم جرافيك | خدمة | Proposed general addition |
| P028 | تغليف مطبوعات بطبقة حماية | متر مربع | Proposed general addition |
| P029 | تركيب لوحات | خدمة | Proposed general addition |
| P030 | تركيب مطبوعات على الجدران | متر مربع | Proposed general addition |

Units describe how the price is applied. For a square-metre line, the creator supplies the billable square metres as quantity; the app does not calculate physical dimensions. Product category and sale kind (product/service) are manager-configurable and do not introduce inventory behavior.

# 24. Operational procedures and release gates

## 24.1 Day-to-day procedures

An employee creates an order, checks item/quantity/price mode and discount, saves it, reviews the final preview, and issues the invoice when the commercial details are final. The invoice print button can then be used independently. The cashier confirms payment when externally received and can print the receipt. A manager records a completed full refund without deleting the order.

Separately, an employee creates a task with its design/mockup and conditions. A technician reviews the shared queue and claims a job before starting. That same technician completes it or records failure with a reason. The creator sees the outcome automatically. There is no hidden financial gating between these separate workflows.

Managers maintain catalog prices before enabling products, assign users appropriate roles, review last backup success and inspect filtered reports. Host maintenance remains a local administrative responsibility, not an in-app manager power to run arbitrary commands.

## 24.2 Pre-release gates

Verify actual Windows/Docker/WSL compatibility and virtualization. Confirm storage capacity against realistic files and backup retention. Set the host's reserved address and local TLS trust on all clients. Confirm the Desktop folder is not cloud-synced. Freeze exact tested software/image versions and ensure the release bundle starts with no downloads.

Configure real catalog prices and active items, approved company/logo assets, bootstrap manager credentials and staff roles. Keep the supplied address unchanged until the manager explicitly corrects it. Provide a clear acknowledgement of invoice locking and the absence of unpaid-invoice cancellation.

Pass the full financial/state/authorization suite, Arabic PDF inspection, sound activation, 10-user load test, offline workflow test and backup-to-new-volume restore drill. Confirm the documented Windows login/start procedure after a reboot. Record the unsupported/unverified host risks that remain rather than checking off a test that was not performed.

## 24.3 Safe updates

Take a verified pre-update backup, pause writes, preserve the current release bundle, install locally staged images, run reviewed migrations and test login/core reads before reopening. Do not automatically update Docker, PostgreSQL majors or the app in the middle of business operations. If schema migration is incompatible with rollback, restore the pre-update snapshot together with the previous images rather than just switching containers.

Keep the last known-good release locally. A Docker image export does not contain the contents of mounted data volumes; back up business data separately. [R20]

# 25. Decision register, exclusions and sources

## 25.1 Architecture decision register

| Decision | Selected approach | Deliberately not selected |
| --- | --- | --- |
| ADR01 | One modular Spring Boot backend | Microservices and distributed transactions |
| ADR02 | Static React bundle served locally | Cloud UI, CDN or required SSR |
| ADR03 | PostgreSQL plus disk attachments | Large Adobe blobs in database or external object storage |
| ADR04 | Independent orders and tasks | Any implicit or explicit order-task relation |
| ADR05 | Financial state separate from invoice-issued flag | Extra order status for invoice issuance |
| ADR06 | Immutable invoice/payment snapshots | Recomputing historical documents from live settings |
| ADR07 | Role grants plus mandatory ownership/state guards | UI-only authorization or universal manager bypass |
| ADR08 | Manual payment/refund marking; installment payments added by amendment 00.15 | Gateways, payment methods and partial refunds |
| ADR09 | SSE with local sounds and polling fallback | Cloud push, email or message broker |
| ADR10 | Local daily consistent dump/file snapshots | Live DB folder copy or container-only backup |
| ADR11 | Approximate bounded resource budget with load test | Promise of exact 20% resource use |
| ADR12 | Local HTTPS and session authentication | Trusting every LAN user automatically |

## 25.2 Known limitations requiring operational awareness

The supplied address may contain a spelling error, but the document preserves it. Real catalog prices and host storage capacity were not supplied and are not fabricated. The mockup timing, issuance-role allocation, discount/manual exclusivity, default print size and backup retention are explicit defaults in section 2.

An issued unpaid order has no internal cancellation route. A paid order has no payment reversal other than the specified full-refund action. A terminal task cannot be reopened, and an InProgress task cannot be reassigned. Manager-only identity does not confer edit-all permissions. These limits follow the chosen simple workflow and must not be bypassed informally in production.

“Permanent storage” means durable records with no automatic business-data expiry, subject to finite disk capacity and the stated recovery limits. Same-disk backup cannot survive loss of that disk. No guarantee of zero downtime after host reboot is made without a successful actual startup test. No claim of legal e-invoicing compliance is made.

## 25.3 Sources and traceability

**User requirements:** the original application description and the latest answers numbered 1–35 in this conversation. All company identifiers, tax-rate assumptions, role/workflow constraints, workload and deployment choices originate there, except previously supplied iMac CPU/RAM noted in section 18.

**F01 — RowadPortfolio(1).pdf**, 13 pages, uploaded by the user. Page 3: service list; pages 1 and 8: premium presentation/visual identity; pages 9–10: promotional products and awards; page 12: older contact information deliberately not adopted. This is an image-based portfolio, not a formal application requirements document.

**F02 — LogoSpecs.pdf**, 10 pages, uploaded by the user. Pages 1–2: updated logo variants; page 3: logo concept; page 4: Almarai typography and word-color treatment; pages 5–6: clear space, minimum sizes and prohibited alterations; pages 7–9: patterns and applications. Suggested UI hex values in this specification are not attributed as official numeric brand specifications.

The technical references below were consulted on 20 September 2026. URLs are supplied as technical bibliography data; the user/business rules remain the authority for scope.

| Ref | Primary technical source | URL |
| --- | --- | --- |
| R01 | React: versions | https://react.dev/versions |
| R02 | Spring Boot: system requirements | https://docs.spring.io/spring-boot/system-requirements.html |
| R03 | PostgreSQL: versioning policy | https://www.postgresql.org/support/versioning/ |
| R04 | Playwright Java: Page.pdf | https://playwright.dev/java/docs/api/class-page#page-pdf |
| R05 | PostgreSQL: sequence functions | https://www.postgresql.org/docs/17/functions-sequence.html |
| R06 | ZATCA: What is e-invoicing? | https://zatca.gov.sa/en/E-Invoicing/Introduction/Pages/What-is-e-invoicing.aspx |
| R07 | OWASP: file upload guidance | https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html |
| R08 | Spring Security: CSRF | https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html |
| R09 | MDN: autoplay and Web Audio | https://developer.mozilla.org/en-US/docs/Web/Media/Guides/Autoplay |
| R10 | Docker Desktop: Windows installation requirements | https://docs.docker.com/desktop/setup/install/windows-install/ |
| R11 | Microsoft: Windows 10 Home/Pro lifecycle | https://learn.microsoft.com/en-us/lifecycle/products/windows-10-home-and-pro |
| R12 | Microsoft: WSL configuration | https://learn.microsoft.com/en-us/windows/wsl/wsl-config |
| R13 | Docker Compose: startup order | https://docs.docker.com/compose/how-tos/startup-order/ |
| R14 | Docker: volume persistence | https://docs.docker.com/engine/storage/volumes/ |
| R15 | Docker Desktop: start-on-sign-in settings | https://docs.docker.com/desktop/settings-and-maintenance/settings/ |
| R16 | PostgreSQL: WAL durability settings | https://www.postgresql.org/docs/current/runtime-config-wal.html |
| R17 | PostgreSQL: SQL dump | https://www.postgresql.org/docs/17/backup-dump.html |
| R18 | restic: backup and deduplication | https://restic.readthedocs.io/en/stable/040_backup.html |
| R19 | restic: retention and repository verification | https://restic.readthedocs.io/en/stable/060_forget.html ; https://restic.readthedocs.io/en/stable/045_working_with_repos.html |
| R20 | Docker Desktop: backup/restore data | https://docs.docker.com/desktop/settings-and-maintenance/backup-and-restore/ |

### 25.4 Dashboard amendment (owner direction, 26 September 2026)

The main page presents six analytics selected by the current user in account settings from a fixed set of 15 order and task metrics. Every aggregate uses the user's current order and task read grants. An own-read grant counts only records created by that user; an all-read grant counts all records in that domain. No grant means no metric from that domain. The initial six are total orders, pending orders, total tasks, completed tasks, monthly sales count and monthly sales value where permitted. Monthly sales include currently paid, nonrefunded orders both created and paid between the first day of the current Riyadh month and the current instant. The API stores each user's six choices and revalidates them after a permission change. The implementation decision is recorded as 00.08 in `docs/implementation-decisions.md`.

### 25.5 Backup partition capacity amendment (owner direction, 27 September 2026)

The backup page identifies the actual local Windows partition containing the approved backup repository. It displays that partition's total capacity and current free space, plus the amount available for a new backup after the configured untouched reserve and any staging allowance on the same partition. Upload storage is identified separately. If the host measurement is missing or stale, the page must say so rather than present another disk's capacity as backup space. Decision 00.09 in `docs/implementation-decisions.md` records this clarification.

### 25.6 Manager backup and isolated restore amendment (owner direction, 27 September 2026)

The manager backup page has Backup and Restore buttons. Backup requests the approved Windows host to create a new snapshot. The new snapshot becomes the current good copy only after it finishes and passes repository, complete isolated file/hash checks, and a temporary network-isolated PostgreSQL restore with schema and core count checks; failure preserves the previous good copy. Retention preserves at least the two latest production snapshots. Restore first restores and verifies the latest published backup in an isolated protected directory and temporary database while live application data remains in place. Any live cutover requires its separate recovery procedure. Decision 00.10 in `docs/implementation-decisions.md` records this change to the earlier no-restore-button decision.

### 25.7 Paid-order task eligibility amendment (owner direction, 27 September 2026)

New tasks may select saved items only from the creator's orders in `PARTIALLY_PAID` or `PAID` status. `PENDING_PAYMENT` and `REFUNDED` orders are excluded from the task order picker and item endpoint and rejected again under the order lock when the task is saved. A database trigger prevents a direct task-line link that bypasses the API. A later refund does not erase an existing task or its historical order-item link. Decision 00.14 records this change to the earlier task-link rule.

### 25.8 Password complexity amendment (owner direction, 27 September 2026)

On first-use setup and later password changes, a new password must contain 8–128 characters, including at least one lowercase letter, one uppercase letter and one digit. Symbols are optional. Apply the same rule on the server and in the password form. Generated temporary credentials used for account creation and resets must also satisfy the rule. Existing passwords continue to authenticate until changed or reset. Decision 00.18 supersedes the earlier 12-character implementation default.

### 25.9 Development live restore and one System Manager account (owner direction, 29 September 2026)

The disposable development backup page also offers a guarded live-data replacement from the latest published verified snapshot. The web entry point must be unavailable to users throughout verification and cutover. Preserve the pre-restore database and finalized files, stage and check the backup, and reopen access only after the restored app is healthy. On failure, recover the prior data before reopening; if recovery is uncertain, keep the web entry point closed. This development procedure does not authorize a production live cutover. Only one account may hold the protected `SYSTEM_MANAGER` role. In the current development installation, `admin@test.com` is that account; remove the role from `e2e_manager` and `syn26_manager`. Backup and restore controls require that protected role and the operations grant.

### 25.10 User action audit and protected log page (owner direction, 30 September 2026)

Record every server-observable `/api/v1` user action, including reads, writes, login attempts, rejected requests, and audit-log reads. Persist an immutable attempt before dispatch and a separate immutable result after dispatch; an attempt without a result remains visible as unresolved after an interruption. Store UTC time, authenticated account identity when available, submitted login name for login attempts, request ID, HTTP method, path without query parameters, safe route pattern, client address, bounded user agent, human/background hint, HTTP status, and duration. Do not store passwords, CSRF/session tokens, request or response bodies, query strings, or uploaded file bytes. Refuse dispatch when the attempt cannot be recorded. Only the protected System Manager with `audit.read` may open the paginated, filtered audit page or read its API. No application user may edit or delete audit records. This later owner direction supersedes the earlier exclusion of a generic audit-history screen in D13; ordinary business deletion rules remain unchanged.

**End of specification.** Changes to business rules should update this document, related migrations/API schemas and acceptance tests together.
