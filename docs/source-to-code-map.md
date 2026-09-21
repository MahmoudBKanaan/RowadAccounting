# ROWAD source-to-code map

This map follows the frozen KB. Paths below are architectural locations, not
claims that the described features already work. At 02.01 the Java packages and
frontend feature directories are scaffolds; only build/context checks exist.

| KB area | Backend owner | Frontend owner | Status |
| --- | --- | --- | --- |
| §5 roles, sessions, authorization | `backend/src/main/java/com/rowad/identity/` | `frontend/src/app/`, `frontend/src/features/admin/` | Scaffold; 00.02 report delegation unresolved |
| §6 catalog and settings | `backend/src/main/java/com/rowad/catalog/` | `frontend/src/features/catalog/`, `frontend/src/features/admin/` | Scaffold |
| §7 orders/prices/VAT | `backend/src/main/java/com/rowad/orders/` | `frontend/src/features/orders/` | Scaffold |
| §8 invoices/receipts/PDF | `backend/src/main/java/com/rowad/documents/` | `frontend/src/features/orders/` | Scaffold |
| §9 payments/refunds | `backend/src/main/java/com/rowad/payments/` | `frontend/src/features/orders/` | Scaffold |
| §10 tasks/uploads | `backend/src/main/java/com/rowad/tasks/` | `frontend/src/features/tasks/` | Scaffold |
| §13 reports | `backend/src/main/java/com/rowad/reporting/` | `frontend/src/features/reports/` | Scaffold; access rule blocked by 00.02 |
| §11 notifications/SSE | `backend/src/main/java/com/rowad/notifications/` | `frontend/src/app/` | Scaffold |
| §§18–19 health/backup operations | `backend/src/main/java/com/rowad/operations/` | `frontend/src/features/admin/` | Scaffold; host gate blocked |
| §16 HTTP API | Module controllers under their owners | Shared same-origin client under `frontend/src/shared/` | Not implemented |
| §17 security | `identity`, per-module guards, `deployment/` | Session/route guards in `frontend/src/app/` | Not implemented |
| §§18–19 Compose/TLS/recovery | `deployment/`, `release/` | — | Templates only; no production Compose |
| §20/§21 acceptance | `backend/src/test/`, `tests/e2e/` | `tests/e2e/` | Context test only; AT/NFR unrun |

Future schema migrations belong in
`backend/src/main/resources/db/migration/`. That directory has only an
explanatory README today: **no production schema or migration is claimed**.
Backend integration tests must use disposable real PostgreSQL, not H2; browser
authorization/concurrency tests require independent sessions.

Implementation decisions and conflicts: `docs/implementation-decisions.md`.
Validation contract: `docs/validation-contract.txt`.
Progress/evidence: `docs/progress.txt` and `docs/evidence/`.

