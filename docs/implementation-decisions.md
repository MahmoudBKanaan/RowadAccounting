INSTRUCTION112 — ASSET/RELEASE AND LOGOUT REVIEW WITH OPEN FINDINGS
2026-10-07 |11 executed scenarios,16 screenshots,48 evidence guards,
111 mandatory modules. Review execution is separate from product acceptance.
Shell/entry cutover blank page, incompatible-detail crash, missing/obscured
upgrade guidance and failed-logout private UI retention remain OPEN. Synthetic inert
hash change is not a distinct production release; actual release pair/staff
acceptance NOT RUN. Arabic operator instructions are a draft, not an app fix.
No executable candidate changes; see asset-release-review.txt and
ASSET_RELEASE_VERIFICATION.json. Full backend/actual branch gate NOT RUN;
launch false. Earlier entries below are historical.

INSTRUCTION111 — ARABIC/RTL REVIEW WITH OPEN FINDINGS
2026-10-07 |8 full review groups plus3-case configured-control supplement,
474 screenshots;39 evidence guards;110 mandatory modules.
Contrast/focus/native-language/date/copy findings remain OPEN. Actual staff
screens/browser languages and complete9-case default suite NOT RUN/PENDING.
Native-zoom factors/DOM checks executed; clipped PNGs do not prove visual acceptance.
No application or dependency change; exact110 candidate reused. See
arabic-ui-review.txt and ARABIC_ACCESSIBILITY_VERIFICATION.json. Review execution
is separate from acceptance. Interrupted test-only TLS cleanup remains blocked
by automatic approval review. Earlier entries below are historical.
Full backend/actual-release gate/installed acceptance NOT RUN; launch false.

INSTRUCTION110 — NETWORK RECOVERY AND STALE DRAFT SAFETY
2026-10-07 | PASS12 scoped browser/API cases,25 focused and79 default frontend
tests, type checking/build/two bundle checks,35 evidence guards;109 modules.
Corrected C53-R01 stale order overwrite, C110-T01 stale task overwrite and
C110-E01 committed-edit503 uncertainty in two frontend files. Fresh candidate
rebuilt; no offline mutation queue. See network-recovery-verification.txt and
NETWORK_RECOVERY_VERIFICATION.json. Earlier entries below remain historical.
Full backend/actual-release gate/installed physical LAN NOT RUN; launch false.

INSTRUCTION109 — AUDIO ACTIVATION AND VISIBLE FALLBACK
2026-10-07 | PASS8 native-media/browser/API cases,17 frontend focused cases
Local ten-second assets, explicit activation, tab-only choices, task alerts,
silent reconnect/repeated events and visible workflows without sound qualified.
No application/asset change; reused exact108 rebuilt candidate.108 mandatory
modules registered. See audio-notifications-verification.txt and
AUDIO_NOTIFICATIONS_VERIFICATION.json. Earlier entries below are historical.
Physical speakers/installed LAN/full release gate NOT RUN; launch false.

INSTRUCTION108 — EVENT AUTHORIZATION AND PRIVATE SESSION CLEANUP
2026-10-07 | PASS10 proxy/browser scenarios,17 frontend focused cases,6 backend units
SSE expiry, role/grant removal, logout, account switch and private cache cleanup
qualified. Background heartbeat/identity/tracking/fallback traffic does not renew
human idle. C108-E01 reconnect identity and C108-E02 late gap cursor corrected.
107 mandatory modules registered. See event-authorization-verification.txt and
EVENT_AUTHORIZATION_VERIFICATION.json. Earlier entries below are historical.
Full backend/actual-release gate, installed multi-PC acceptance and elapsed-hour
waits NOT RUN. Other blockers OPEN; approvals pending; launch false.

INSTRUCTION107 — SSE TRANSPORT AND SCHEDULER ISOLATION
2026-10-07 | PASS10 browser/API cases,18 policy/sound cases,1 Spring regression
Normal delivery, actual heartbeat/unbuffered90second lifetime, read timeout,
reconnect, replay, deduplication, retention gaps and fallback polling qualified.
C107-S01 cold-render scheduler starvation corrected with a dedicated bounded
SSE lane; no new event type or installment event.106 mandatory modules registered.
See sse-transport-verification.txt and SSE_TRANSPORT_VERIFICATION.json.
Earlier entries below are historical. Full release gate/installed multi-PC LAN
acceptance NOT RUN. Other blockers OPEN; approvals pending; launch false.

INSTRUCTION106 — EVENT REFRESH AND SAFE PAYMENT RECONCILIATION
2026-10-07 | PASS8new/15cashier-retry/4freshness cases |105mandatory modules
C60-R01 corrected and retested for version refresh, reconnect, PAID state and SPA
remount; original key/body retained, current balances refetched. Existing chooser
invalidation corrected. Every-installment durable event is optional item204 in
KBsection26. Fresh79-unit build/typecheck/bundle PASS; KB/hash guard preserved.
See event-sessions-verification.txt and EVENT_SESSIONS_VERIFICATION.json.
Earlier entries below are historical. Other blockers OPEN; installed LAN/full
release gate NOT RUN; reporting sign-off PENDING; production untouched; launch false.

# Adopted implementation decisions

Reconciled 2026-10-04 against the complete frozen rowad.zip working tree.
Authority: latest explicit user instructions, then executable source, then
docs/KNOWLEDGE_BASE.md revision 2.1 as its description. Old proposals do not
override implemented behavior. Source presence is not production acceptance.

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
| D19 | Protect `SYSTEM_MANAGER`, retain its users.manage/roles.manage grants, and prevent removing the last active manager assignment under a serialized role lock. | Multiple protected managers are allowed. Protected operations require membership and grant. Instruction 17 demonstrated F03: an expired temporary-credential assignment still counts, so the stronger last-login-usable-manager claim fails three API regressions. |
| D20 | Fresh migrations retain 30 inactive/unpriced starter rows and add 58 active/priced workbook rows. | These are migration seed values, not verified current business prices or the contents of a live database. |

Additional current rules: passwords are validated as 8–128 Unicode code points with lowercase, uppercase and digit; new task delivery hours are required at the HTTP create boundary (1–8,760); configured price review does not block payment; and a later refund does not erase an existing linked task.

Sources: [S02–S10], [S13], [S16–S17].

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
| Provenance | Earlier documentation overstated the scope of recorded history. | Preserve implemented creators, issuers, installment cashiers, refund actor, technician claim/outcome, complaint decisions and order-review events. These records are not complete API read/denial/login auditing; see instruction 19 verification. |
| Restore UI | Verification and live cutover were conflated. | BACKUP and isolated RESTORE_VERIFY are implemented; real cutover is a separately controlled host procedure. |
| Reports/dashboard | All reports manager-only; simple paid-only calculations. | Explicit delegated report grants; separate permission-scoped dashboard; installment-aware financial position and final-payment monthly-sales rule. |
| Events | Every payment necessarily emits an event within two seconds. | Final payment emits ORDER_PAID; non-final installments use current tracking polling. Faster events are optional. |
| Backup copy | Prior ToDo imposed a second physical device without a new scope decision. | Same-PC local repository remains the requested baseline. Independent copy is recommended and conditional on approval. |
| Recovery defects | Older validators implicitly required the old one-payment model. | Retain current installment/complaint features and fix backup/restore code to protect their complete current state. |
| Performance/support | Old defaults and historical PASS statements were treated as current verification. | Separate source configuration, proposed benchmarks, actual host support checks and release-bound executed evidence. |

## 25.2 Known limitations and remaining corrections

F01 complaint-file inclusion/completeness and F02 installment-aware restore validation were demonstrated upload defects within existing functionality. Instructions 9-12 correct them and record passed disposable source regressions in docs/complaint-only-recovery-review.txt and docs/restore-financial-invariants-review.txt. Installed package/host recovery qualification remains pending; these scoped results do not qualify a production release. Instruction 6 closed the expected KB checksum mismatch through a reviewed one-line build baseline update and four guard cases. CI prerequisites, old release metadata and minimum-sample recovery assumptions still require qualification work. Optional section 26 is separate from current release qualification. Non-final-payment events remain separately scoped.

This as-implemented KB does not promise recovery from loss of the same PC/disk, unlimited file retention, statutory invoicing/accounting compliance, automatic settlement verification, instant polling-based cross-client updates or untested pre-login availability. It does not prohibit separately approved changes; it prevents historical proposals from silently becoming required new scope.

The earlier I001–I039 and 00.xx entries remain available in the frozen
upload as historical provenance. They are superseded where the register
above differs. Optional future scope is recorded only in KB section 26;
its items are excluded from mandatory current release completion.

## Current review and qualification status — instruction 8

The frozen upload, checksum baseline review and focused API review are recorded
in the production preparation records. The 13 API contract tests passed for the
current source publication; this is narrower than production acceptance. See
`docs/kb-baseline-review.txt` and `docs/api-contract-review.txt`.

All AT01–AT68 and NFR01–NFR15 remain NOT RUN against an identified installed
production candidate. Earlier PASS/PARTIAL, host observations, screenshots and
development bundle results remain historical, with their original scope. No
historical amendment becomes a new prerequisite through a checklist or test
asset. Mandatory qualification verifies current behavior and fixes demonstrated
integrity/recovery defects; optional KB section 26 adds no completion demands.

The release boundary retains external official accounting/invoicing. Local tax
invoice-style PDFs remain internal previews, with no claim of fiscal clearance
or reporting. Business configuration and host qualification are pending, rather
than grounds to change current customer, price, installment, task, complaint,
review or dashboard behavior.

The five operating responsibilities and authority allocation are in
`../../PRODUCTION_OPERATING_RESPONSIBILITIES.txt`; their names/acknowledgements
are pending. They impose no new application role or protected-manager limit.


Instruction 17 protected-manager verification — 2026-10-05 local:
30 real PostgreSQL/API regressions executed: 27 PASS, 3 FAIL, no errors/skips.
Multiple managers (four through API), protected role/core grants, session revocation
and nine lock-observed API races passed. F03: an expired temporary-credential manager
still counts as active, allowing the only login-usable manager to be deactivated,
unassigned or deleted. The stronger last-usable-manager claim is not qualified.
See docs/protected-manager-safeguards-review.txt. No application/role/schema changes;
KB/hash guard/frozen source unchanged. All 83 candidate rows remain NOT RUN and
launch NOT APPROVED. This failed source safeguard requires resolution or an explicit
reviewed decision; it is not an optional KB-only feature-completion demand.

Instruction 19 business provenance verification — 2026-10-05 local:
Source and fresh restored JVM regressions PASS against real PostgreSQL 17.11 and
Flyway V1-V46. Nine known distinct actors cover creator, document issuer, installment
cashiers, full-refund actor, technician claim/outcome, complaint submitter/decider
and order-review ACCEPT/RESET/INVESTIGATE history. Eight business-table records,
21-table full-row fingerprint, saved labels after five actor name/role/activity
changes, actor FKs, two task files and a complaint-only file survive recovery.
Current business/financial restore verifiers PASS. This is scoped authenticated
service/database/archive recovery; installed release/host/browser acceptance NOT RUN.
It is not a complete history of API reads, denials or login attempts. No application,
role or migration change. See docs/business-provenance-recovery-review.txt.
F03 remains OPEN, approved production users/destination remain pending, all 83
candidate rows remain NOT RUN and launch NOT APPROVED.

Instruction 20 protected/delegated capability verification — 2026-10-05 local:
15 real HTTPS/PostgreSQL regressions PASS, zero failures/errors/skips. All six
protected groups require SYSTEM_MANAGER membership plus their explicit grant:
refund, users, roles, price review, complaint review and operations. User creation
and role assignment additionally require both users.manage and roles.manage.
Grant-only custom roles and manager membership without grant deny direct requests;
forbidden refund/review/complaint delegation is rejected on role CREATE and UPDATE.
Four one-grant delegated catalog/settings/report-read/report-export roles work
without manager membership; current grant removal revokes sessions and denies fresh
requests. Denied business/identity writes and command queues remain unchanged.
222 recorded API assertions plus 10 existing client route/refetch tests PASS.
Only test operations queue files are written; host backup/restore workers NOT RUN.
See docs/protected-delegated-capabilities-review.txt. No application/schema changes;
F03 remains OPEN, production provisioning pending, all 83 candidate rows NOT RUN,
launch NOT APPROVED. This is authorization verification, not universal API auditing.

Instruction 21 manager/active-task concurrency verification — 2026-10-05 local:
34 actual HTTPS/PostgreSQL cases: 31 PASS, 3 FAIL, zero errors/skips. 32 races
have observed runtime locks: simultaneous user/role/core and non-core grant edits,
role deletion, active-task guards and claim-first administrative interleavings.
Passing cases preserve fresh manager login/admin access; legitimate equivalent
technician grants and first-use password recovery preserve task outcomes/attribution.
F03 remains OPEN: expiry plus concurrent removal leaves zero login-eligible managers
(deactivate 200, unassign 200, delete 204); the three expected safety regressions
stay red. Current active-assignment checks do not prove login usability. AT31 and
full release qualification have NOT passed. No generic-audit fail-closed dispatcher
is required or added. See docs/manager-active-task-concurrency-review.txt.
No application/schema/production data changes; all 83 candidate rows NOT RUN,
approved provisioning pending and launch NOT APPROVED.

Instruction 22 existing manual-price review verification — 2026-10-05 local:
15 real HTTPS/PostgreSQL cases including Chromium page workflow, four existing
service/database cases and one existing client API-contract test PASS, no final
failures/errors/skips. ACCEPT/INVESTIGATE, required reason, independent review
revision, stale refetch, draft RESET and runtime append-only history checked.
Review decisions preserve commercial/financial/document/task locks; payment and
linked task start/completion work while PENDING or INVESTIGATING, with no ACCEPT
prerequisite. No application/schema/KB change. See
docs/manual-price-review-verification.txt. Earlier failed fixture evidence retained.
All 83 candidate rows remain NOT RUN; launch NOT APPROVED; F03 remains OPEN and
approved production provisioning pending. These are targeted source/page checks.

Instruction 23 manager Backup/Restore verification — 2026-10-05 local:
Nine actual HTTPS/PostgreSQL cases (including rendered Chromium controls and actual
restic/fresh-database recovery primitives) and eight host contract/dispatch checks
PASS. Only BACKUP and RESTORE_VERIFY are queued. Restore uses a separate stage and
fresh no-network database; surviving post-backup source rows/files and repository
hashes remain intact. No restore-live mapping or application change is added.
Host dispatch/argument checks use explicit boundary stubs; installed protected
worker/ACL/scheduler/LAN qualification is NOT RUN. See
docs/operations-restore-verification.txt. All 83 candidate rows remain NOT RUN;
launch NOT APPROVED, F03 OPEN and approved production provisioning pending.

Instruction 24 administrative regression qualification — 2026-10-05 local:
Added explicit two-valid-manager API regression and a scoped mandatory runner/catalog
for protections, delegation, review history and finite operation boundaries.
108 fresh database/API cases: 102 PASS/6 F03 FAIL, zero errors/skips. Both valid
managers retain independent fresh admin access; multiple-manager assignment allowed.
Eight host contract and eleven client cases PASS. Sequential/concurrent expiry
tests stay red and qualification returns nonzero; last login-usable safety has NOT
passed. Generic API-audit/fail-closed, manager maximum-one and browser replacement
features are excluded from mandatory qualification. See
docs/administrative-regressions-review.txt. Test/documentation changes only;
production untouched, F03 OPEN, all 83 candidate rows NOT RUN, launch NOT APPROVED.

Instruction 25 clean build environment — 2026-10-05 local:
Preserved declared Java 21, Node 24.19.0, npm 11.17.0 and PostgreSQL 17.11.
Actual fresh tools report Temurin 21.0.12.1+1, Node 24.19.0, npm 11.17.0,
PostgreSQL 17.11 and wrapper-pinned Maven 3.9.16. Vendor availability was checked
independently; Java/Node archives match upstream SHA-256, Maven matches upstream
SHA-512 and wrapper SHA-256, PostgreSQL matches a fresh EDB HTTPS download
(not a claimed separately published checksum). npm's Node engine range accepts
this Node version. See docs/build-environment-review.txt and
deployment/build-toolchain.json. Repeat with
pwsh -NoProfile -File tests/release/clean-build-environment.Tests.ps1.
Fresh working-tree input copy, extracted tools, private seeded download caches,
npm ci installations, outputs and marked loopback PostgreSQL: 36 selected
Java/database tests, 68 frontend cases, 2 bundle checks,
typecheck and backend/frontend/renderer packaging PASS. This is build compatibility,
not a full passing qualification. Initial 67/68 frontend run retained; corrected
only its superseded all-labels-in-KB assertion, preserving executable labels and
the KB hash. No production changes or artifact publication; F03 remains OPEN,
all 83 installed candidate rows NOT RUN, approved provisioning pending and launch
NOT APPROVED. Existing build.ps1 and its KB guard remain unchanged.

Instruction 26 controlled connected acquisition — 2026-10-05 local:
Verified vendor availability/provenance, package license evidence and integrity
before an offline freeze: Maven wrapper/distribution, 1,142 licensed Maven
JAR/POM inputs, 80 lock-verified npm packages, six Windows browser/runtime ZIPs,
Java/Node/PostgreSQL tools, Windows/Linux restic and three pinned Linux base images.
Fresh app/web/maintenance images and all three bases exported; their payload blob
hashes verified. Private-cache offline builds, 68 frontend cases and two bundle
checks PASS. Windows Chromium/Firefox/WebKit and the actual Linux Java/Chromium
Arabic PDF helper execute offline. Twelve input/freeze guard checks PASS.
See docs/connected-inputs-review.txt and docs/dependency-inputs.json; retain original
licenses/notices and corresponding source evidence with the selected inputs.
Final packaging now checks this catalog before output mutation and selects its
licensed caches and artifact/license handoff. Development packaging and historical
bundle verification retain their existing behavior. No KB/toolchain/lock changes.
Do not freeze yet: supplied logo/icon/audio redistribution rights are pending and
F03 qualification failures remain OPEN. License evidence is not blanket approval.
All 83 installed acceptance rows remain NOT RUN. Production users/credentials,
installed services, live data and the frozen uploaded snapshot are unchanged;
release NOT FROZEN, launch NOT APPROVED. No KB-only feature requirement added.

Instruction 27 fresh lockfile installations and builds — 2026-10-05 local:
Both frontend and browser-test npm ci installations PASS in a fresh working-tree
copy, with private verified caches and Node 24.19.0/npm 11.17.0. Uploaded Maven
wrapper 3.3.4 uses its verified private Maven 3.9.16 distribution and Java 21;
clean backend/renderer package and compilation of 310 main/111 test sources PASS.
Frontend 68 unit tests, typecheck, production build and two bundle checks PASS
against newly generated dist. No old node_modules, target or dist imported;
lockfiles, source, KB and existing production guards unchanged. Repeat with
pwsh -NoProfile -File tests/release/fresh-working-tree-build.Tests.ps1.
See docs/working-tree-build-review.txt for commands, output hashes and scope.
Backend test execution and browser scenarios are NOT RUN in this build step;
-DskipTests is explicit and does not qualify F03. All 83 installed acceptance
rows remain NOT RUN. Media rights pending, offline release NOT FROZEN, production
untouched and launch NOT APPROVED. No implemented behavior or dependency pin change.

Instruction 28 declared Windows CI PostgreSQL prerequisite — 2026-10-05 local:
CI full-suite now provisions the exact reviewed PostgreSQL 17.11 EDB Windows x64
archive before consuming PGBIN. Install-CiPostgres.ps1 downloads into a fresh
RUNNER_TEMP directory, checks the build-toolchain SHA-256 pin, extracts native
DLLs/notices, verifies seven executable versions and exports PGBIN plus
ROWAD_CI_PG_BIN through GITHUB_ENV only after success. Existing suite/version
guards stay intact; no machine service or production database is installed.
Eleven regressions and fresh local database dump/restore PASS. Actual workflow
setup body and next-process PostgreSQL preflight also PASS locally; YAML and all
86 deployment/release PowerShell scripts parse. See docs/ci-postgres-prerequisite-review.txt.
Hosted GitHub execution and the full suite for this prerequisite-only fix are
NOT RUN. F03 stays OPEN, all 83 installed acceptance rows NOT RUN; existing
release/rights/ownership approvals pending. Production untouched, launch NOT APPROVED.

Instruction 29 complete backend source qualification — 2026-10-05 local:
EXECUTED, FAILED QUALIFICATION (F03). All 108 annotated Java test classes
executed against real disposable PostgreSQL 17.11 where database integration is
required; no H2 dependency or substitute appears on any recorded test classpath.
Current distinct executed cases: 524 PASS, 6 FAIL, 0 ERROR. The six
failures reproduce expired-second-manager/last-usable-manager protection defects
in the manager API and administrative concurrency suites. Multiple valid managers
remain permitted. The application/schema/grants were not modified to mask failures.
Original full invocation: 478 discovered cases, 434 PASS, 1 test-helper path FAIL,
43 conditional SKIP. The old helper hardcoded one cached cluster path; its reviewed
test-only repair uses the existing marker and physical-server guard. Fresh isolated
recheck of all 17 affected snapshot/guard/invoice tests PASS. All eight conditionally
guarded source test classes were then executed in genuine fresh administration or
source/restored recovery fixtures; their initial skips remain in raw evidence.
Raw totals across baseline/recheck/supplements: 593 executed cases,
584 PASS, 9 FAIL (three resolved historical harness/setup failures),
0 ERROR, 43 original conditional SKIP. Repeated class runs and the
two recovery phases are separate raw executions; distinct current counts deduplicate
class/test display names, and never silently convert a skipped test into a pass.
Schema upgrades, finance, authorization, files, complaints, reports/native PDF,
database concurrency and actual isolated recovery ran. Two browser-bearing guarded
attempts initially lacked Playwright in the focused copy; their raw failures remain.
Lockfile npm ci, fresh frontend build/bundle checks and verified Chromium corrected
the fixture, then both suites ran again in fresh destinations with unchanged code.
InvoiceIT is now registered in default Surefire discovery.
See docs/backend-full-suite-review.txt and retained
production-records/BACKEND_FULL_SUITE.json. KB/build hash guards and frozen archive
remain intact. All 83 installed-release acceptance rows remain NOT RUN; hosted CI
NOT RUN, offline release NOT FROZEN, production untouched, launch NOT APPROVED.

Instruction 30 — Windows PowerShell release/recovery guard qualification — 2026-10-05:
EXECUTED, PASS on Windows 10.0.19045 x64 / PowerShell 7.6.5. All 93 current
deployment/test/operator PS1 sources plus four historical fixture PS1 sources
parse: 97 PASS, 0 errors. Historical fixtures were parsed, not executed.
All 21 selected current release/recovery guard suites PASS in a fresh filesystem
copy of current source inputs; no HEAD-only build or old generated output was used.
Twelve native/binary/interruption cases PASS, with an independent byte-for-byte
1 MiB golden comparison. Complete output with exit 37 remains FAILED; captured
exit 23 cannot be masked by a later exit 0. All success states reject failed runs.
Terminated native writers leave FAILED and partial bytes. Abrupt host termination
leaves RUNNING, partial output and an abandoned mutex requiring review; RUNNING
is not success. Interrupted host-command processing markers block replay.
The installed maintenance mutex/worker and production stores were not exercised.
The release audit was reviewed and aligned to 68 AT + 15 NFR, schema version 2.
Eight fresh cases pass, including rejection of the old 65-row ledger, duplicate,
NOT RUN, different-candidate, missing added-criterion evidence and incomplete KB
inputs. Historical progress flags no longer impose obsolete feature demands.
The earlier 65-row fixture acceptance and before/after guard sources are retained.
The native regression is wired into the existing Windows CI guard job, with its
own result path and mandatory nonzero-exit rejection. YAML and four effective
PowerShell run blocks parse; hosted CI remains NOT RUN. PostgreSQL provisioning
and the backend CI job retain the instruction 28 prerequisite correction.
All 21 suites also passed in the first attempt, but the qualification wrapper's
final inventory comparison had an operator-precedence error. That wrapper exited
1 and wrote no success index; its failed orchestration and complete raw suite
evidence remain intact. The comparison was corrected, equal/changed inventories
were tested, before/after inventories were persisted, and the entire 21-suite
qualification reran in a second fresh source copy. The latest run is PASS.
Windows PowerShell 5.1 rejects the operator helper before mutation. Its first
file invocation was blocked by existing Restricted policy, then the same trusted
source was evaluated in memory to exercise the application runtime guard.
Neither runtime's execution policy was changed. Source tests do not certify
other PowerShell minor versions, packaged/installed production or hosted CI.
Full current archive/file inventory, restored financial/business validation,
empty-installation scope, last-good backup preservation and packaging guards ran.
See docs/windows-guard-qualification.txt and production-records/WINDOWS_GUARD_QUALIFICATION.json.
The instruction 29 six F03 last-usable-manager failures remain OPEN. Current
83 installed-release acceptance rows remain NOT RUN; hosted CI NOT RUN,
offline release NOT FROZEN, launch NOT APPROVED. KB/build and uploaded archive
SHA-256 pins are unchanged. No application business logic or migration changed.

## Payment processing boundary — instruction 62, 2026-10-06

Payment processing remains external unless the project owner explicitly expands
scope. The existing payment command records an externally verified event and
creates the installment/receipt/state history. It does not charge a card, move
money or automatically confirm bank settlement. PAID is an application status;
it is not provider settlement confirmation. External official accounting and
invoicing remain in use. This documentation adds no gateway, payment-method
capture, bank polling, settlement state or application role.

Cashiers verify receipt through the approved external process before recording
the amount, then reconcile ROWAD records with that external evidence. Use
[the Arabic cashier briefing](cashier-payment-training.md). Staff briefing and
acknowledgement remain NOT RUN. The existing ambiguous-result defect C60-R01
remains OPEN/BLOCKING; documentation does not repair or qualify that behavior.
