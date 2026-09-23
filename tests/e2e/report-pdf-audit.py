"""Inspect the real eight-template PDF samples with searchable text and page geometry."""

import json
import io
import re
import sys
import zipfile
from pathlib import Path

import pdfplumber


def audit(path: Path) -> dict:
    family = path.stem.removeprefix("16.05-")
    expected_ids = {f"{family}-row-{index:05d}" for index in range(1, 81)}
    ids: list[str] = []
    page_text: list[str] = []
    bad_boxes = 0
    arabic_glyphs = 0
    with pdfplumber.open(path) as pdf:
        for page in pdf.pages:
            text = page.extract_text() or ""
            page_text.append(text)
            ids.extend(re.findall(rf"{re.escape(family)}-row-\d{{5}}", text))
            arabic_glyphs += sum("\u0600" <= char <= "\u06ff" or
                                 "\ufb50" <= char <= "\ufeff" for char in text)
            for char in page.chars:
                if (char["x0"] < -0.5 or char["x1"] > page.width + 0.5 or
                        char["top"] < -0.5 or char["bottom"] > page.height + 0.5):
                    bad_boxes += 1
        assert len(pdf.pages) >= 2, f"{family}: expected page breaks"
    assert len(ids) == 80, f"{family}: {len(ids)} text-searchable identifiers"
    assert set(ids) == expected_ids, f"{family}: missing/duplicate identifiers"
    assert arabic_glyphs > 100, f"{family}: missing searchable Arabic glyphs"
    if family not in {"task-overview", "technician-activity"}:
        assert re.search(r"\b\d+\.\d{2}\b", "\n".join(page_text)), (
            f"{family}: LTR decimal amount missing")
    assert bad_boxes == 0, f"{family}: {bad_boxes} glyphs clipped outside page bounds"
    # Chromium repeats the table's thead at the top of continuation pages.
    continuation_headers = [text.splitlines()[0] for text in page_text[1:]]
    assert len(set(continuation_headers)) == 1, f"{family}: inconsistent repeated headers"
    return {"family": family, "pages": len(page_text), "ids": len(ids),
            "arabicGlyphs": arabic_glyphs, "clippedGlyphs": bad_boxes,
            "headerRepeated": True, "bytes": path.stat().st_size}


root = Path(sys.argv[1])
results = [audit(path) for path in sorted(root.glob("16.05-*.pdf"))]
assert len(results) == 8, f"expected eight templates, found {len(results)}"
cross = {}
for name in ("cross-feature-invoice", "cross-feature-report"):
    path = root / f"{name}.pdf"
    if not path.exists():
        continue
    with pdfplumber.open(path) as pdf:
        text = "\n".join(page.extract_text() or "" for page in pdf.pages)
    for amount in ("207.00", "180.00", "27.00"):
        assert amount in text, f"{name}: missing cross-feature amount {amount}"
    cross[name] = {"pages": len(pdf.pages), "amounts": ["207.00", "180.00", "27.00"]}
large = None
large_path = root / "16.05-order-register-2001.zip"
if large_path.exists():
    with zipfile.ZipFile(large_path) as bundle:
        manifest = json.loads(bundle.read("manifest.json"))
        assert manifest["complete"] is True
        assert manifest["rowCount"] == 2001
        assert manifest["pdfPartCount"] == 2
        assert [part["rowCount"] for part in manifest["parts"]] == [2000, 1]
        assert manifest["additiveRowTotals"]["gross"] == "230115.00"
        ids = []
        page_count = 0
        clipped = 0
        for part in ("part-001.pdf", "part-002.pdf"):
            with pdfplumber.open(io.BytesIO(bundle.read(part))) as pdf:
                page_count += len(pdf.pages)
                repeated = []
                for page in pdf.pages:
                    text = page.extract_text() or ""
                    ids.extend(re.findall(r"order-register-row-\d{5}", text))
                    if page.page_number > 1:
                        repeated.append(text.splitlines()[0])
                    for char in page.chars:
                        if (char["x0"] < -0.5 or char["x1"] > page.width + 0.5 or
                                char["top"] < -0.5 or char["bottom"] > page.height + 0.5):
                            clipped += 1
                assert len(set(repeated)) <= 1, f"{part}: table header changed"
        assert len(ids) == 2001 and len(set(ids)) == 2001
        assert clipped == 0, f"large export: {clipped} glyphs outside page bounds"
        assert set(ids) == {f"order-register-row-{i:05d}" for i in range(1, 2002)}
        large = {"rows": len(ids), "parts": 2, "pages": page_count,
                 "clippedGlyphs": clipped,
                 "gross": manifest["additiveRowTotals"]["gross"]}
print(json.dumps({"templates": results, "large": large, "crossFeature": cross},
                 ensure_ascii=False, indent=2))
