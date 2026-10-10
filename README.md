Instruction 104 — reporting interpretation and business approval
Reports and dashboards are MANAGEMENT SUMMARIES, not a full ledger or statutory
return. Current outstanding, partial collected, historical/current paid, period
events and monthly-sales formulas are documented with examples in
docs/reporting-operational-interpretations.txt. Named business sign-off is
PENDING in docs/reporting-interpretation-approval-register.json. Formula changes
require separate scope; no existing finding is waived and launch is not approved.

# ROWAD — Arabic LAN orders, payment status, production tasks and reporting

This is the writable production preparation copy of the **complete uploaded working
tree**, including modified, untracked and ignored uploaded files, nested component
archives and embedded Git history. It was not created by checking out HEAD.

The adopted [knowledge base](docs/KNOWLEDGE_BASE.md) revision 2.1 describes the
executable upload. Explicit user instructions take precedence, followed by code;
older documents are corrected when they disagree. See
[documentation reconciliation](docs/documentation-reconciliation.txt).

The implementation includes required customer name/Saudi mobile and buyer billing,
configured dimensions/options/manual line pricing, 0/5/10 discounts, multiple
installments and full refund, quotations/receipts/full-order previews, linked
production tasks with permanent line claims, complaints and attachments, price
reviews, six selected dashboard metrics, eight report families, authenticated
sessions, scoped events and local sound assets. Flyway migrations run V1–V46.

## Release boundary

The release covers local authenticated LAN order, payment-status,
production-task and reporting operations. External official accounting and
invoicing remain in use: this code does not implement their full replacement.
The tax-invoice-style PDF is an internal preview and does not establish fiscal
clearance or reporting. See [release boundary](docs/release-boundary.txt).

Payment processing remains outside this application unless the project owner
explicitly expands scope. Marking payment records an externally verified receipt
of funds; it does not charge a card, move money or automatically confirm bank
settlement. PAID and generated receipts describe ROWAD's recorded state.
Use the [Arabic cashier briefing](docs/cashier-payment-training.md) for external
verification, installments, reconciliation and uncertain results. Briefing delivery
and staff acknowledgement remain NOT RUN; preparing the guide does not train staff.


## Development startup

`Start-Rowad.cmd` and `Start-Rowad.ps1` start the development stack. The current
directory must be used for this copy; do not substitute an absolute path to a
different checkout. Development startup is not production activation.

## Production preparation

Production Compose and guarded host scripts already exist under `deployment/`.
Production ordinary startup uses `deployment/scripts/start.ps1 -ConfigPath <protected-config>`;
fresh installation and recovery have separate guarded procedures. Preserve
`rowad_pgdata`, finalized files, configuration and protected secrets.

[Storage-safety procedures](docs/storage-safety-procedures-144.md) distinguish
container replacement from volume/Docker-data deletion and physical disk loss.
Ordinary launch shortcuts contain no destructive reset/prune/volume cleanup.
The procedures include a native disposable-copy test; installed business/reboot
persistence under instruction 143 remains blocked.

The release is **NOT APPROVED**. No full build, production acceptance, deployment or launch
approval is implied by documentation adoption or focused source checks. Instruction 9 fixes finalized-file
discovery, inclusion and restored counts for task and complaint attachments; see
[finalized-file discovery review](docs/finalized-file-discovery-review.txt).
[Recovery completeness review](docs/recovery-completeness-review.txt) records the
coordinated version 2 formats and independent restored-database file checks.
[Complaint-only recovery review](docs/complaint-only-recovery-review.txt) records
a passed encrypted backup, fresh restore and authorized HTTPS download with
matching original SHA-256. [Financial restore review](docs/restore-financial-invariants-review.txt)
records corrected installment/receipt/full-refund validation and 43 passed
PostgreSQL cases. [Refund validation review](docs/restored-refund-validation-review.txt)
makes aggregate amounts and the designated link explicit, with 49 passed cases.
[Restored financial states](docs/restored-financial-states-review.txt) now verifies
all 53 cases through individual archives and fresh database restores, including
every requested payment state and invalid-state rejection.
[Restored business state](docs/restored-business-state-review.txt) extends checks
to complaints/files, task claims/tombstones, commercial document snapshots,
price-review history and at least one protected manager. All 65 rich restored
cases and an actual V46 schema compatibility restore passed.
[Recovery drill scopes](docs/recovery-drill-scopes-review.txt) separates
snapshot-only verification (including zero business records) from representative
release workflows. Four fresh restores and 28 scope checks passed without adding
transactions to empty restored snapshots.
Installed package/host recovery qualification remains pending
under KB section 19. Historical evidence
describes its original test context and is not a current production PASS.

## Build and verification

Use `deployment/scripts/test.ps1` for the guarded disposable full suite and
`deployment/scripts/build.ps1` for build-only artifacts. The KB hash guard
is retained and pinned to the final adopted KB through a reviewed one-line
refresh. All four guard regression cases passed; see `docs/kb-baseline-review.txt`.
Portable tool locations and dependency locks are in
`docs/toolchain-lock.txt`. Production acceptance is defined by KB sections 20–21
and `tests/acceptance-matrix.txt`, including AT01–AT68 and NFR01–NFR15.

`deployment/scripts/generate-openapi.ps1` regenerates the API artifact from the
existing Java catalog and DTOs. Controllers and services remain authoritative;
all 77 business mappings and named controller query parameters/headers are
checked against the publication. See [API description review](docs/api-contract-review.txt).

Secrets and live customer files belong in protected host locations, outside source.
The unchanged development folder remains at `../../rowad`; this preparation copy
is at `production-work/rowad`. The immutable evidence is under
`../../snapshot-freezes/rowad-cdb41bb3be09`.

## Current qualification status

The adopted KB revision 2.1 is the implementation description; its SHA-256 is
`781418518cff358f950f7116816e1f70a76bcf70ceb8d63c99417e5e9facb951`.
The complete upload is frozen, the checksum guard has been tested, and the
13 focused API contract tests passed. These results have their recorded source
scope; they do not qualify a packaged production release or the target host.

All 83 current acceptance criteria (68 AT and 15 NFR) remain **NOT RUN** against
an identified production candidate. See [acceptance matrix](tests/acceptance-matrix.txt)
and [release gate](docs/release-gate.txt). Historical evidence retains its original
date, inputs and limitations; it cannot be carried forward as current PASS.
The legacy 50-AT audit/ledger needs alignment before it can evaluate this scope.

Release work protects current implemented behavior: F01 installed complaint-file recovery qualification,
F02 installed installment/refund recovery qualification, valid empty-installation recovery,
build/CI/package provenance, actual host/LAN/storage qualification and approved
business configuration. Production does not depend on implementing KB-only
amendments. Optional KB section 26 adds no mandatory launch or acceptance gates.

Operating names and acknowledgements remain pending in
[the responsibility record](../../PRODUCTION_OPERATING_RESPONSIBILITIES.txt).
The developer, Windows host operator, business approver, backup owner and recovery
decision-maker are operating responsibilities; they do not add application roles.
No production launch or destructive recovery is authorized by these documents.


Instruction 17 verification executed 30 PostgreSQL/API regressions: **27 PASS,
3 FAIL**. Four active managers and nine database-lock-observed API races confirmed
multiple-manager support and existing protection. **F03 remains unresolved:** an
expired temporary credential can leave an active manager unable to log in while
the API removes the only usable manager. See [manager safeguard review](docs/protected-manager-safeguards-review.txt).
No application or migration changes were made; launch remains unapproved.

Instruction 18 production-user provisioning is **NOT RUN**, awaiting the approved
roster, production destination/release and responsible manager/operator. The
[blank approval register](docs/production-user-approval-register.json) contains no
accounts or passwords. One isolated HTTPS/PostgreSQL regression passed five
administration/loss scenarios using fresh random identities and secrets. A second
usable manager can reset a lost credential; complete administrator loss requires
separately authorized host recovery. F03 remains open. See the
[provisioning review](docs/production-user-provisioning-review.txt).

Instruction 19 business provenance **PASS** in source and a fresh isolated restore:
nine known actors, saved issuer/cashier labels, installment/refund attribution,
technician outcomes, complaint decisions and order-review events are retained.
Full retained rows and three final-file hashes match. See the
[provenance recovery review](docs/business-provenance-recovery-review.txt).
This verifies existing business history; it is not a complete record of API reads,
denials or login attempts. Installed acceptance remains NOT RUN; F03 stays open
and approved production-user configuration remains pending.

Instruction 20 protected/delegated capability checks **PASS**: 15 real HTTPS/PostgreSQL
regressions verify membership plus grant for sensitive actions, independent delegated
catalog/settings/report grants, custom-role denials and permission-change revocation.
Ten existing client route/refetch tests also pass. See the
[capability review](docs/protected-delegated-capabilities-review.txt).
This does not qualify installed acceptance or host command execution. Production
remains untouched; F03 stays open and approved user provisioning remains pending.

Instruction 21 manager/active-task concurrency: **31 PASS, 3 FAIL** across 34 actual
HTTPS/PostgreSQL cases. Passing races preserve current task guards and fresh manager
access after legitimate changes. Three concurrent expiry cases reproduce open F03,
so last login-usable manager safety remains unqualified. See the
[concurrency review](docs/manager-active-task-concurrency-review.txt).
Application/schema/production data are unchanged; no generic audit dispatcher was
added. Installed acceptance remains NOT RUN and launch remains NOT APPROVED.

Instruction 22 manual-price review **PASS**: 15 real HTTPS/database cases including
the rendered Chromium page, four existing database/service regressions and one
client API test. Decisions, investigation reason, separate review revision and
append-only history preserve commercial locks and usual payment/task eligibility.
See the [review verification](docs/manual-price-review-verification.txt).
Production is unchanged; installed acceptance remains NOT RUN and F03 remains open.

Instruction 23 manager Backup/Restore **PASS** in targeted verification: nine
HTTPS/database/page/recovery cases and eight host contract checks. Controls queue
only BACKUP/RESTORE_VERIFY; isolated restoration preserves surviving source data.
See [operations verification](docs/operations-restore-verification.txt).
Installed protected worker qualification remains NOT RUN; launch is not approved.

Instruction 24 administrative regressions: **102 PASS / 6 FAIL** across 108
database/API cases; eight host contract and eleven client checks PASS. The new
two-valid-manager test passes. F03 last login-usable-manager regressions remain red.
The [scoped regression runner](tests/release/administrative-regressions.Tests.ps1)
excludes hypothetical API-audit and maximum-one-manager requirements and returns
nonzero while mandatory tests fail. See [review](docs/administrative-regressions-review.txt).
Production is unchanged; installed acceptance NOT RUN and launch not approved.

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


Instruction 31 — security input qualification (2026-10-05)
Security qualification is BLOCKED. Exact inputs and freshly built candidate images were inventoried and scanned; findings have explicit blocking dispositions, with no risk acceptance. See docs/release-security-qualification.txt and its JSON/JSONL evidence registers. Verified provenance, licensing, checksums and pinned versions do not establish vulnerability safety. No dependency declarations were changed; any future update requires rebuilding, full applicable retesting and rescanning the exact final archive/image inputs. Existing F03, asset-rights, operating-owner and installed-acceptance blockers remain.


Instruction 32 — complete release-ref test gate (2026-10-05)
CI now targets all pushed branches/tags and all PR targets. The stable Required release test gate rejects failed/cancelled/skipped required jobs; pushed refs additionally require the dedicated prepared Windows runner. Final packaging reruns all mandatory tests after building the exact image exports, archives full command/version/exit/source/image/test evidence and rejects incomplete, stale or tampered qualification. See docs/complete-release-test-gate.txt. Local configuration regression results do not constitute an actual release run. Release ref UNASSIGNED, remote rules/runner availability NOT VERIFIED, hosted CI and complete release qualification NOT RUN; existing F03/security/rights/owners/83-row acceptance blockers remain. KB, build hash guard and uploaded archive identity are unchanged.
