# Browser tests

`contexts.spec.mjs` opens four independent Microsoft Edge browser contexts at
once, labelled employee, cashier, manager and technician. It checks separate
cookies and local storage on a tiny loopback test server. These synthetic actor
labels are **not** authenticated Rowad accounts and do not prove authorization.
Never turn a synthetic browser check into an authorization pass.

`real-auth.spec.mjs` uses four independent HTTPS browser contexts against the
actual Spring session/CSRF API and the marked disposable PostgreSQL database.
It verifies role-scoped Arabic navigation and direct API denials,
logout/session-loss handling, and forced and voluntary password changes. The
fixed `real-auth-seed.sql` credentials are disposable test data, not approved
staff identities. The user and role editor specs still simulate API responses
for focused UI interactions; their backend commands are tested separately
against disposable PostgreSQL and HTTPS.

`auth-and-roles.spec.ts` adds the two manager+employee and manager+cashier
combinations. It checks the exact effective grants for all six accounts,
protected admin endpoints, CSRF rejection, a guessed user ID, and that
unreleased financial/report routes remain closed. `real-service.mjs` supplies
the local same-origin HTTPS test proxy to both real-service specs.

The `fixtures/accounts.example.json` shape reserves four disposable account
slots for future LAN acceptance. Real staff credentials belong only in ignored
`fixtures/accounts.local.json` or protected test-only configuration, never in
source or business accounts. Later LAN acceptance must use separate staff
sessions at the actual local Rowad origin and check server-side permissions
and concurrent writes without importing these fixture credentials.

The exact Playwright 1.63.0 npm lock is local. The browser test uses the
installed Microsoft Edge channel and does not download a browser or require a
cloud service. Run the full suites through `deployment/scripts/test.ps1 -FreshDatabase`.
`-BrowserOnly` may rerun browser checks against the already
migrated marked test database; it cannot recreate the database or substitute
for the full suite. Reports are written beneath ignored `tests/evidence/`.
