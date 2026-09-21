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
| D10 | Default | Maximum attachment size is exactly 100,000,000 bytes per file; maximum 10 files per task, uploaded separately. | Makes “100 MB” and request limits unambiguous. |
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
2. Allow Unicode letters, Unicode decimal digits, `.`, `_` and `-` only. The first and last character must be a letter or digit. Reject control/format characters, bidi overrides and whitespace inside the normalized username.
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
- The outer file remains subject to the exact 100,000,000-byte per-file limit, checksum, random storage key, authenticated parent-task access, `Content-Disposition: attachment` and `X-Content-Type-Options: nosniff`.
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

## Decision amendment register

No defaults or confirmed requirements have been amended as of 21 September 2026.

| Decision ID | Date | Affected rule | Classification | Project-owner direction | Implementation/test impact |
| --- | --- | --- | --- | --- | --- |
| _None_ | — | — | — | — | — |

## Open source conflicts

These are not rule changes and must not be silently resolved:

- Report authorization: KB §5.2 permits delegation of non-protected report grants, while §§5.1, 13 and 15 describe reports as manager-only. Report routes and exports remain blocked until the project owner selects one rule under instruction 00.02.
- Catalog, company-settings and operations authorization: KB §5.2 permits non-protected delegation while several §15 routes describe manager actions. Protected-membership guards must not be added or removed without a recorded decision. Refunds and user/role administration remain manager-protected as explicitly required.
