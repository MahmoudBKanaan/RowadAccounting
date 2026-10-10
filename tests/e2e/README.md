# Browser acceptance and test coverage

Reconciled 2026-10-04 against the complete frozen rowad.zip working tree.
Authority: latest explicit user instructions, then executable source, then
docs/KNOWLEDGE_BASE.md revision 2.1 as its description. Old proposals do not
override implemented behavior. Source presence is not production acceptance.

`contexts.spec.mjs` synthetic context isolation does not prove Rowad account
authorization. Real-service session/CSRF tests use disposable test accounts
and marked PostgreSQL resources; their credentials are not staff accounts.

Business routes, report APIs and SSE are implemented in this upload. Review
existing assertions against required customer/buyer fields, configured
pricing, installments, eligible order-linked tasks, complaints/replies,
price reviews and dashboards. Older fixtures may assume previous behavior.

Use `deployment/scripts/test.ps1 -FreshDatabase` for the full guarded suite.
`-BrowserOnly` is a scoped rerun, not full database/build acceptance. Specs
requiring real origins/accounts/certificates must record skips honestly.
LAN/Arabic/PDF/sound/backup acceptance requires exact candidate and host
evidence. All 83 criteria in `tests/acceptance-matrix.txt` remain UNRUN in
this documentation pass. No full or browser suite was run here.
