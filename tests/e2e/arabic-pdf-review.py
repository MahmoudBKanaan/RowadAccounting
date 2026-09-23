"""Read-only audit of test-only Arabic invoice, receipt and report samples."""

import io
import json
import re
import sys
import zipfile
from pathlib import Path

import pdfplumber


def inspect_pdf(source, expected_id, minimum_pages=1, landscape_a3=False):
    with pdfplumber.open(source) as pdf:
        assert len(pdf.pages) >= minimum_pages
        texts = [page.extract_text() or "" for page in pdf.pages]
        joined = "\n".join(texts)
        assert expected_id in joined, f"missing searchable identifier {expected_id}"
        assert sum("\u0600" <= char <= "\u06ff" for char in joined) > 50
        width = (1190, 1192) if landscape_a3 else (590, 600)
        assert all(width[0] < page.width < width[1] and
                   840 < page.height < 845 for page in pdf.pages)
        bounds = sum(char["x0"] < -0.5 or char["x1"] > page.width + 0.5 or
                     char["top"] < -0.5 or char["bottom"] > page.height + 0.5
                     for page in pdf.pages for char in page.chars)
        assert bounds == 0, f"{bounds} glyphs outside page"
        return {"pages": len(pdf.pages), "id": expected_id,
                "arabicGlyphs": sum("\u0600" <= char <= "\u06ff" for char in joined),
                "clippedGlyphs": bounds}


root = Path(sys.argv[1])
invoice_path = Path(sys.argv[2]) if len(sys.argv) > 2 else root / "invoice-100-lines-test-only.pdf"
receipt_path = Path(sys.argv[3]) if len(sys.argv) > 3 else root / "receipt-test-only.pdf"
invoice = inspect_pdf(invoice_path, "00000042", 10)
receipt = inspect_pdf(receipt_path, "00000042")
with pdfplumber.open(receipt_path) as pdf:
    text = "\n".join(page.extract_text() or "" for page in pdf.pages)
    assert re.search(r"0512345678", text), "leading-zero mobile is missing"
    assert "R-00000042" in text, "leading-zero receipt number is missing"
with pdfplumber.open(invoice_path) as pdf:
    all_text = [page.extract_text() or "" for page in pdf.pages]
    assert all("I-00000042" in text and "00000042" in text for text in all_text), (
        "an invoice page lost its identifying numbers")
    assert "I-00000042" in "\n".join(all_text), "leading-zero invoice number is missing"

report_root = root / "16.05"
families = sorted(report_root.glob("16.05-*.pdf"))
assert len(families) == 8
reports = {}
for path in families:
    family = path.stem.removeprefix("16.05-")
    reports[family] = inspect_pdf(path, f"{family}-row-00001", 2, True)

archive = report_root / "16.05-order-register-2001.zip"
with zipfile.ZipFile(archive) as bundle:
    manifest = json.loads(bundle.read("manifest.json"))
    assert manifest["complete"] is True and manifest["rowCount"] == 2001
    assert [part["rowCount"] for part in manifest["parts"]] == [2000, 1]
    first = inspect_pdf(io.BytesIO(bundle.read("part-001.pdf")),
                        "order-register-row-00001", 2, True)
    second = inspect_pdf(io.BytesIO(bundle.read("part-002.pdf")),
                         "order-register-row-02001", landscape_a3=True)
print(json.dumps({"scope": "existing test-only samples, no physical print",
                  "invoice": invoice, "receipt": receipt, "reports": reports,
                  "zip": {"rowCount": 2001, "parts": [first, second]}},
                 ensure_ascii=False, indent=2))
