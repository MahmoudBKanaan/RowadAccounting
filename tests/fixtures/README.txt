22.01 RELEASE ACCEPTANCE FIXTURE REGISTER — TEST ONLY
===================================================

Isolation contract
------------------
Run deployment/scripts/test.ps1 -FreshDatabase only with its built-in marker,
loopback database rowad_test_0205, and C:\RowadBuildCache\disposable root. The
script refuses a non-disposable cluster. For installed/offline/restore checks,
make a separate acceptance installation with separate Compose project, DB
volume, upload root, certificate, repository and test-only account. Never run
these seeds, payment commands or destructive tests against production. Never
copy acceptance invoices, payments or refund events into the live database.

Existing executable fixtures
----------------------------
tests/e2e/fixtures/real-auth-seed.sql: individual protected manager, employee,
cashier, technician and forced-password accounts; manager+employee and
manager+cashier combined accounts; an unprotected custom-role account with
refund/operations grants for protected-membership rejection checks; two active test-only catalog items priced
115.00 and 46.00. The test runner loads this into the guarded database.
backend/src/test/java/com/rowad/identity/AuthorizationITTests.java exercises
custom-role membership and the protected-manager boundary; custom grant alone
must not authorize a refund or operations action.
backend/src/test/java/com/rowad/orders/pricing/PricingModeResolverITTests.java
and OrderPricingServiceTests.java exercise catalog/manual prices, decimal
quantities and the preset discounts. Do not treat 115.00 as a real company
price.
backend/src/test/java/com/rowad/payments/FinancialEventQueryIntegrationTests.java
and tests/e2e/payment-chronology.spec.ts exercise later refund attribution;
the release run must also pin the September/October Riyadh boundary.
backend/src/test/java/com/rowad/documents/DocumentSnapshotIntegrationTests.java
and tests/e2e/documents.spec.ts retain issued/paid document snapshots for
hash/content comparison after catalog/company changes.
backend/src/test/java/com/rowad/tasks/TaskWorkflowITTests.java and
TaskClaimConcurrencyITTests.java cover Created, InProgress, Completed, Failed
and ownership/conflict outcomes; separate design and optional mockup fixtures
are in TaskAttachmentBindingIntegrationTests.java.
tests/load/seed-history.sql and materialize-designs.mjs build the disposable
36,500-order/18,250-task history. Their README in tests/evidence/performance/
records the prior loopback run, not final release acceptance.

Real agency design samples: MISSING. See
test-fixtures/adobe-samples/SAMPLE-STATUS.txt. Obtain approved, sanitized
representative AI/PSD/PDF/CDR assets, expected behavior, SHA-256, size and
business approval before AT33, AT40, the staff pilot or NFR13 can be signed.
Synthetic bytes establish size/security behavior only; they do not prove real
agency application compatibility or print fidelity.

Manual fixture preparation in the isolated installation
-------------------------------------------------------
1. Record the separate DB/volume/upload/repository identities and confirm no
   production endpoint or root is in use. Load only the test-only accounts.
2. Create catalog/manual-price orders with multiple lines and decimals. Keep
   one unissued pending, one issued-unpaid, one paid-before-issue, one issued
   paid and one paid/refunded. Capture pre/post immutable PDF hashes.
3. Set controlled local timestamps in the disposable test database for a
   September payment and October refund; never backdate live financial data.
4. Create standalone tasks in each state; use separate creator/technician
   identities for own/other and racing-claim checks. Bind approved design
   samples and optional mockup only to test tasks.
5. Seed the historical load separately; verify counts before timing tests.
6. For volume deletion, power-loss, low-disk and restore checks use a further
   sacrificial copy, not the only acceptance copy or sole backup.

Known coverage and release blockers
-----------------------------------
The source-to-test paths in tests/acceptance-matrix.txt are execution entry
points, not proof they currently pass or exhaust every manual observation.
The earlier synthetic run had an OpenAPI backend failure and two browser
failures; see docs/evidence/23.05-staff-pilot-preflight.txt. The prior
disposable performance run failed the small-invoice target; see
tests/evidence/performance/README.md. No final installed LAN/offline candidate,
approved design samples or production-equivalent recovery snapshot is on
record. Keep all affected criteria UNRUN or FAIL, never PASS by inheritance.
