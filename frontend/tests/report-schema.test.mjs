import test from "node:test";
import assert from "node:assert/strict";
import { navigationFilters, reportConfig, reportConfigs } from "../src/features/reports/reportSchema.ts";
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

test("changing report types retains only dates with matching meaning", () => {
  const source = new URLSearchParams("dateBasis=issue&from=2026-09-01&to=2026-09-30&itemId=secret&page=3");
  const event = navigationFilters(source, reportConfig("payment-refund-activity"));
  assert.equal(event.toString(), "from=2026-09-01&to=2026-09-30");
  const product = navigationFilters(source, reportConfig("products-services"));
  assert.equal(product.toString(), "from=2026-09-01&to=2026-09-30&dateBasis=issue");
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
