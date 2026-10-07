import test from "node:test";
import assert from "node:assert/strict";
import { navigationFilters, reportConfig, reportConfigs, reportInitialFilters } from
  "../src/features/reports/reportSchema.ts";
import { exportFilters, reportJobCommand } from "../src/features/reports/reportJobsApi.ts";

test("unified analytics offers every implemented report with supported date bases", () => {
  assert.equal(reportConfigs.length, 8);
  assert.equal(new Set(reportConfigs.map((report) => report.key)).size, 8);
  for (const report of reportConfigs) {
    assert.ok(report.label);
    assert.ok(report.dateBases.length);
    assert.ok(report.chart.length);
    assert.ok(report.chart.every((key) => key && typeof key === "string"));
  }
  assert.deepEqual(reportConfig("internal-vat").dateBases.map(([key]) => key),
    ["issue", "event"]);
  assert.equal(reportConfig("profit"), undefined);
});

test("changing report types clears the previous report's dates", () => {
  const source = new URLSearchParams("dateBasis=issue&from=2026-09-01&to=2026-09-30&itemId=secret&page=3");
  const event = navigationFilters(source, reportConfig("payment-refund-activity"));
  assert.equal(event.toString(), "");
  const product = navigationFilters(source, reportConfig("products-services"));
  assert.equal(product.toString(), "dateBasis=issue");
  const today = new Date("2026-09-27T21:00:00Z");
  assert.equal(reportInitialFilters(reportConfig("payment-refund-activity"), event, today).toString(),
    "dateBasis=event&from=2026-09-28&to=2026-09-28");
  assert.equal(reportInitialFilters(reportConfig("products-services"), product, today).toString(),
    "dateBasis=issue");
});

test("payment activity defaults to today's Riyadh date without replacing chosen dates", () => {
  const config = reportConfig("payment-refund-activity");
  const beforeRiyadhMidnight = new Date("2026-09-27T20:59:59Z");
  const afterRiyadhMidnight = new Date("2026-09-27T21:00:00Z");
  assert.equal(reportInitialFilters(config, new URLSearchParams(), beforeRiyadhMidnight).toString(),
    "dateBasis=event&from=2026-09-27&to=2026-09-27");
  assert.equal(reportInitialFilters(config, new URLSearchParams(), afterRiyadhMidnight).toString(),
    "dateBasis=event&from=2026-09-28&to=2026-09-28");
  const chosen = new URLSearchParams("dateBasis=event&from=2026-09-01&to=2026-09-30");
  assert.equal(reportInitialFilters(config, chosen, afterRiyadhMidnight).toString(),
    chosen.toString());
  assert.equal(reportInitialFilters(config, new URLSearchParams("dateBasis=event&from=2026-09-01"),
    afterRiyadhMidnight).toString(), "dateBasis=event&from=2026-09-01");
  assert.equal(reportInitialFilters(reportConfig("order-register"), new URLSearchParams(),
    afterRiyadhMidnight).toString(), "dateBasis=creation");
  for (const other of reportConfigs.filter((report) => report.key !== "payment-refund-activity")) {
    const defaults = reportInitialFilters(other, new URLSearchParams(), afterRiyadhMidnight);
    assert.equal(defaults.has("from"), false, other.key);
    assert.equal(defaults.has("to"), false, other.key);
  }
});

test("order reports can filter the partially paid state", () => {
  for (const key of ["order-register", "sales-by-employee", "products-services"]) {
    const status = reportConfig(key).filters.find((filter) => filter.key === "status");
    assert.ok(status?.options?.some(([value]) => value === "PARTIALLY_PAID"), key);
  }
});

test("export captures the current semantic filters and omits visible pagination", () => {
  for (const report of reportConfigs) {
    const params = new URLSearchParams({ dateBasis: report.dateBases[0][0],
      from: "2026-09-01", to: "2026-09-30", page: "3", size: "25" });
    const filters = exportFilters(params);
    assert.deepEqual(filters, { dateBasis: report.dateBases[0][0],
      from: "2026-09-01", to: "2026-09-30" });
    assert.deepEqual(reportJobCommand(report.key, filters), {
      operation: "reports.export", path: "/api/v1/report-jobs", method: "POST",
      body: { type: report.key, filters },
    });
  }
});
