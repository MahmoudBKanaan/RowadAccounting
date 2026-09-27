# Development synthetic dataset

This dataset was loaded into the **current `rowad_dev` database** on 2026-09-26.
It is marked by usernames beginning `syn26_`, customer names beginning
`بيانات اصطناعية`, and deterministic fixture IDs or idempotency keys beginning
`rowad-syn26` / `synthetic-2026`. Do not use it in a production database.

## Test accounts

All eight accounts use the development-only password `Rowad-Test-2026!`.

| Username | Role | Main scenario |
| --- | --- | --- |
| `syn26_manager` | SYSTEM_MANAGER | Refunds, settings/reports, management reads |
| `syn26_sales_a` | EMPLOYEE | Own orders and linked production tasks |
| `syn26_sales_b` | EMPLOYEE | Configured catalogue orders and manual prices |
| `syn26_cashier` | CASHIER | Invoice issue and payment confirmation |
| `syn26_tech_a` | TECHNICIAN | Complete/fail assigned tasks |
| `syn26_tech_b` | TECHNICIAN | In-progress/fail assigned tasks |
| `syn26_designer` | DESIGNER | Designer permissions and screens |
| `syn26_auditor` | SYNTHETIC_AUDITOR | Read-only orders, tasks, documents, reports |

These are separate from the existing `admin@test.com` account. The manager
role does not include cashier powers; use the cashier account for invoice and
payment testing.

## Scenarios in the database

- 24 dated, single-line orders reference existing catalogue items AA43 and
  AA58. They cover customer/company billing, quantities and discounts.
- Three additional orders created through the API cover square metres with
  centimetre length/width, linear metres with centimetre length, pieces,
  catalogue options, 5% and 10% line discounts, and a manually entered price.
  The manual-price order is flagged for manager review and can still be invoiced
  and paid.
- Invoices, payments, receipts, and refunds cover pending, paid and refunded
  financial states. The document queue contains corresponding PDF jobs.
- Six production tasks cover CREATED, IN_PROGRESS, COMPLETED and FAILED, two
  technicians, application options, saved order-line links, and downloadable
  PDF design attachments.
- Eight export jobs contain materialized datasets for every report family.
- An unselected, valid one-pixel brand asset and a future-due, harmless file
  cleanup job exercise otherwise empty operational tables. Existing company
  settings and other singleton/system records are preserved.

**The catalogue is unchanged:** 19 categories, 88 items, and 47 options.
The fixture references existing catalogue IDs and does not write any of its
three tables.

## Fixture order and verification

The SQL files guard against execution outside `rowad_dev`. These scripts are
intended for the current development installation, not as a production
migration or a reset command. The workflow scripts use fixed idempotency keys
and are intended to be run once on a newly seeded development database.

1. Run `seed-core.sql` with `psql` as the development database administrator.
2. Run `seed-finance.mjs` while the local HTTPS app is available.
3. Run `seed-tasks.mjs` after Flyway migration V31 has been applied.
4. Run `seed-configured-orders.mjs`, `seed-manual-flow.mjs`, then `seed-reports.mjs`.
5. Run `seed-support.sql`, then `verify.sql` with `psql`.
6. Run `verify-api.mjs` and `verify-accounts.mjs` against
   `https://localhost:8443/`.

`verify.sql` prints all table counts, the catalogue counts, state
distributions, and consistency checks. A nonempty report dataset is temporary
by design and expires after 24 hours; rerun report exports when testing that
queue later. The current development stack has no configured PDF renderer;
invoice, receipt and report jobs can remain pending or retrying. Their
snapshots and materialized report rows are present for testing.
