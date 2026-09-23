# 22.03 Arabic and print review — 2026-09-23 (Asia/Riyadh)

Result: PARTIAL. This is developer-PC and test-only evidence, not an AT40/AT41
workstation or physical-printer acceptance signoff.

## Browser review on this PC

- `tests/e2e/arabic-client-review.spec.ts` passed on installed Microsoft Edge
  and Google Chrome, each forced to an English browser locale. It visited 21
  current custom routes per browser, including the eight report views, and
  checked Arabic document language, RTL, bundled Almarai, custom labels and
  status text, viewport width, report-filter geometry and Arabic date errors.
  `page-inventory.json` records the 42 browser/path results; `screenshots/`
  contains representative real browser captures. The successful guarded
  browser-only run is `tests/evidence/20260923-221735-57b7c497/summary.txt`.
- The review found overlapping report filters/table cells and the English
  native `mm/dd/yyyy` date placeholder. The unified report filters now have
  a responsive grid, scrollable readable table and a numeric Gregorian date
  input with Arabic validation. The order-list date filters use the same
  numeric entry approach. Two stale development messages were corrected.
- The browser test checks a fixed English-control lexicon and visible route
  inventory; it is not a human review of every state or every role. Prior
  auth, error, notification and report tests remain supporting evidence, not
  a substitute for intended-client review.

## PDF sample review

- `samples/` contains test-only synthetic invoice, receipt, all eight report
  PDFs and the 2,001-row local ZIP. `sample-manifest.json` records byte sizes
  and SHA-256 for each. These samples do not use an approved production logo.
- `tests/e2e/arabic-pdf-review.py` passed against those samples. Its result is
  `pdf-audit.json`: 14-page A4 invoice, one-page A4 receipt, eight four-page
  A3 reports and both ZIP parts (75 plus one page), searchable identifiers,
  Arabic glyphs and zero glyphs outside page bounds. The separate full
  `tests/e2e/report-pdf-audit.py` pass found all 2,001 distinct ZIP row IDs,
  80 per report family and repeated headers. The receipt preserves the
  leading-zero order/receipt numbers and 0512345678 mobile.
- Raster inspection of first/last invoice pages, the receipt and the eight
  report first pages found joined legible Arabic. The 100-line invoice's final
  totals page initially omitted its invoice/order identifiers. The invoice-v2
  template now repeats them with the final totals; the local Chromium renderer
  and targeted Java tests passed after the fix. The original issued-document
  snapshot contract still retains earlier PDF bytes independently.
- PDF text extraction can return Arabic presentation forms in visual order;
  searchable text and visual joining were checked separately.

## Acceptance work still required

- This PC has only virtual destinations (Microsoft Print to PDF/XPS,
  OneNote and Fax); no intended physical printer is installed. No installed
  LAN release was found. A physical invoice/receipt print, cancellation,
  low-ink review or reprint could not be performed. Prior
  authenticated PDF-read tests show repeat downloads leave business totals
  and document numbers unchanged; they do not prove native print dialogs or
  paper output. The operating system/browser print dialog may use the
  workstation's language even though the app's controls are Arabic.
- `frontend/public/assets/sounds/ASSET-STATUS.txt` confirms the three
  approved local WAV files are absent. A test-only Audio spy previously
  confirmed one sound call for a live task event and no replay burst; it did
  not prove audible output. A closed, suspended, muted or logged-out tab
  cannot guarantee a sound. Run AT41 with approved WAVs and an actual active
  client browser; the user previously authorized this PC and said to skip
  checks that require a second computer.
- Final AT40/AT41 and Arabic/print NFR signoff needs the installed release,
  actual intended browser/printer, approved branding/sounds and a human
  operator listening and inspecting the printed pages. No such pass is
  claimed here.
