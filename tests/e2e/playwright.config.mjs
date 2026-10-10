import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: ".",
  testMatch: ["*.spec.mjs", "*.spec.ts"],
  fullyParallel: false,
  forbidOnly: true,
  workers: 1,
  retries: 0,
  timeout: 30_000,
  outputDir: process.env.ROWAD_TEST_EVIDENCE_DIR
    ? `${process.env.ROWAD_TEST_EVIDENCE_DIR}/browser-artifacts`
    : "../evidence/browser-direct-artifacts",
  reporter: [
    ["list"],
    ["junit", {
      outputFile: process.env.ROWAD_TEST_EVIDENCE_DIR
        ? `${process.env.ROWAD_TEST_EVIDENCE_DIR}/browser-junit.xml`
        : "../evidence/browser-direct-junit.xml",
    }],
  ],
  use: {
    browserName: "chromium",
    channel: "msedge",
    headless: true,
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
});
