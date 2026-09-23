# Migration location

`V1` installs the Spring Session JDBC tables. It was already applied to the
disposable integration database, so instruction 03.01 uses `V2`, not `V001`
(Flyway treats both `V1` and `V001` as version 1). Do not edit the V1 checksum.

`V2` installs identity, assignment, immutable brand-asset and singleton company
tables. It seeds only the company identity confirmed in the frozen KB; contact
fields and logo remain null. Permission catalog and role grants are **not**
seeded by this step: authorization (especially reports) remains blocked by the
unresolved KB §5.1/§5.2 conflict. This schema is not a usable accounting app.

`V3` implements instruction 03.02. Its numeric version is 3 because `V2`
already exists (`V002` would be the same Flyway version). It adds the fixed
seven I004 categories, catalog item, exact order-number sequence, order and
line tables, category/kind/name/unit/price/tax snapshots, checks and deferred
line-total reconciliation. The 30 suggested starter items are **not** inserted:
their actual prices and manager-approved category/kind assignments are still
missing. No price or item activation is fabricated. Invoice linkage is deferred
until the document migration creates the invoice table. No task/payment-method/
stock/fulfilment linkage is introduced. No order API or financial action is
released by this schema migration.

`V4` implements instruction 03.03. `V003` would collide with the existing
numeric version 3. It adds distinct invoice/receipt sequences and generated
`I-`/`R-` numbers, immutable issue-time JSON/HTML snapshots, versioned logo
references, bounded database-stored PDF caches, insert-only payment/refund
events and reciprocal invoice/order links. Deferred triggers check the three
financial states against payment/refund/receipt rows and exact amounts. This
does not expose issuance, payment, refund, render or print APIs; role checks,
idempotency and transaction locking belong to later services. The 10 MB PDF
cache bound is provisional implementation default I009, not a KB byte limit.

`V5` implements instruction 03.04. `V004` would collide with existing numeric
version 4. It adds independent production tasks with I001 `T-` numbers, the
four-state task lifecycle, seven configurable application-option definitions
and immutable per-task Arabic label snapshots. Finalized `file_object` records
carry opaque UUID storage keys, size, MIME classification, SHA-256, uploader
and verification time. Task attachments refer only to those verified records
and preserve creator/uploader/attachment provenance; a deferred constraint
requires at least one design. Temporary uploads track their own token, owner,
staging key, state and 24-hour expiry. The schema contains no order-task FK.
It cannot prove that bytes have actually been flushed/moved on the host; the
streaming/finalization service and secure download API remain later work.

`V6` implements instruction 03.05. `V005` would collide with existing numeric
version 5. It adds an ordered minimal `domain_event` delivery queue, one
durable render job per invoice/receipt, durable report exports with fixed
requester/filters/as-of and 24-hour result expiry, the singleton maintenance
lease, and actor/operation/key-scoped idempotency records with replay status,
body and location. Due/lease/expiry indexes support later workers and cleanup.
Worker claim tokens, lease expiry and retry states are explicit schema fields;
no worker, maintenance gate, SSE replay, report route or command-idempotency
service is activated by this migration. Report authorization is still blocked
under instruction 00.02. These tables are internal coordination, not a
general edit-history or user-visible audit module.

`V7` implements the migration portion of instruction 03.06. `V006` would
collide with the already applied numeric V6. The four business sequences were
created by V3/V4/V5; V7 checks their bigint/start/min/max/increment/no-cycle/
cache contract without consuming, restarting or replacing any sequence. Order
allocation and eight-digit JSON formatting are in the backend services. No
order-create API exists yet, so no financial issuance action is released.

`V8` implements instruction 03.07 because `V007` would collide with numeric
V7. V3 and V4 already enforce most money bounds, phone/mode/discount checks,
line and order reconciliation, deferred financial-state consistency, immutable
documents/events and limited runtime grants. V8 pins the current MVP line VAT
snapshot to 15%, freezes lines of issued-but-unpaid orders, prohibits a
commercial rewrite in the same update that changes financial state, and
rejects backwards or unrelated metadata changes on locked orders. It does
not introduce an administrative bypass or grant schema-control privileges.
`DatabaseIntegrityTests` exercises direct SQL as `rowad_runtime`, including
actual commit failures. Business authorization and service transactions are
still required before any financial API is released.

`V9` implements instruction 03.08 because `V008` would collide with numeric
V8. V5 already checks all four task field combinations, time ordering,
Created-only edits/deletion and child-content locks. V9 prevents direct SQL
from inserting a task already claimed or terminal, disallows backwards or
unrelated metadata edits after claim, and fails migration if `rowad_runtime`
inherits schema/role-administration power from `rowad_migrator` or default
powerful roles. Existing RESTRICT foreign keys keep referenced users, catalog
items/categories, files, brand versions and financial documents; historical
brand/document triggers and privileges remain unchanged. Unused users/items
and Created tasks may still be deleted where no other history references them.
The later application services must authenticate the claiming/closing identity;
the shared database runtime principal cannot prove who clicked a task action.

`V10` adds complementary query indexes for catalog-line drill-down,
actor-first payment/refund histories and terminal-task queues. The core KB
§14.4 indexes already exist in V3–V6 and are not duplicated. `V009` would
collide with numeric V9. `V11` seeds the 26 exact KB permission keys/Arabic
labels, four default roles and their explicit KB §5.1 grants, and 30 KB §23
catalog names/units as inactive unpriced records. `V010` would collide with
numeric V10. Company settings and task options were seeded by V2/V5, and V11
does not reapply them over operator edits. Category/kind and role-code defaults
are recorded as I013, not attributed to the KB. Manager report grants are
seeded but report routes/exports stay blocked pending 00.02. No user account,
password, or actual selling price is in migration data. Released migrations
must remain immutable; the next change was introduced as V12.

`V12` adds a durable dispatch cursor for each immutable `domain_event`.
The insert trigger queues new events in the same transaction and backfills
already committed events. Runtime gets only SELECT/INSERT/UPDATE on the
dispatch table; the INSERT grant is required because its trigger runs under
the runtime caller. `EventDispatcher` performs bounded SKIP LOCKED claims,
token-guarded acknowledgement and retry/expired-lease recovery. No transport
is installed until authenticated SSE delivery can recheck current grants.
After this migration is released, change it only through V13 or later.

`V13` adds the one-use manager bootstrap marker and an optional 24-hour
temporary credential expiry column. On upgrade, any existing app user consumes
the bootstrap opportunity. Normal application startup never calls the local
bootstrap command.

`V14` adds durable login-throttle buckets and a reset-only one-use credential
marker. The bootstrap credential retains its V13 24-hour forced-change behavior;
the one-use marker is enabled only for manager password resets. Future schema
changes after this development migration must use V15 or later.

`V15` adds nullable `catalog_version_snapshot` to order lines. Earlier lines
cannot be assigned the live item's present version as though it were their
sale-time version. `OrderLineSnapshotService` now locks the active item and
category, verifies the client-observed price/version and returns an exact
snapshot for a containing order transaction. No order command is released by
this migration. Future schema changes must use V16 or later.

`V16` adds the explicit `STAGED` temporary-upload state. `V17` retains the
validated safe name, MIME classification and SHA-256 recorded during streamed
intake. `V18` reserves a separate final storage key before finalization, so a
move that outlives a failed database transaction can be validated and safely
referenced on retry. Existing older staged rows without validated metadata or
a final key are not silently promoted; they require a fresh upload.

`V19` adds a durable queue for expired staging and unreferenced final-file
cleanup. The runtime role can lock `file_object` rows while rechecking live
attachments; its narrow `UPDATE (id)` privilege enables PostgreSQL row locks,
while the existing immutable-metadata trigger still rejects actual updates.

`V20` adds a singleton event-retention watermark. The seven-day cleanup worker
advances it in the same transaction as deletion, so an expired replay cursor
is recognizable even when no delivery events remain. The runtime role has
only SELECT/UPDATE access to this coordination row.

`V21` stores each queued report's bounded, request-time dataset in JSONB
chunks of at most 100 rows, with a separate manifest for the exact summaries,
filters, requester and as-of time. The job and all chunks commit together under
one repeatable-read snapshot. Creation rejects more than 100,000 rows or
128 MiB instead of truncating. Creation also limits unexpired stored input to
512 MiB and active jobs to 32; a cleanup pass removes transient input after
24 hours and fails an unrendered expired job. This is temporary export input,
not a business history or permanent report archive.

Provision separate `rowad_migrator` (database owner) and `rowad_runtime` login
roles before starting. Flyway connects as the migrator; JPA/session DML uses the
runtime role. The migration revokes public schema creation and grants the
runtime role only table-specific DML. Database-level CONNECT and role creation
are administrator provisioning steps, not app startup behavior. Put both role
credentials in external protected configuration, never in this repository.
