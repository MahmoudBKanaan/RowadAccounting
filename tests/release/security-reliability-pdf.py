"""Native logical-word search and pixel equivalence of real Chromium PDFs."""
from pathlib import Path
import hashlib, json, sys
import pypdfium2 as pdfium

root = Path(sys.argv[1]).resolve(strict=True)
assert root.is_relative_to(Path('C:/RowadBuildCache/disposable').resolve(strict=True))
raw = root / 'pdf'
repaired = root / 'pdf-repaired'
rendered = root / 'pdf-fixed' if (root / 'pdf-fixed').is_dir() else raw
results = []
def check(name, passed, **evidence):
    results.append(dict(name=name, passed=bool(passed), **evidence))
def found(document, query):
    for page in document:
        text = page.get_textpage()
        try:
            search = text.search(query)
            hit = search.get_next()
            search.close()
            if hit is not None:
                return True
        finally:
            text.close()
            page.close()
    return False
def same_pixels(a, b):
    with pdfium.PdfDocument(a) as first, pdfium.PdfDocument(b) as second:
        check(a.name + ': page count unchanged', len(first) == len(second))
        for i in range(len(first)):
            x = first[i].render(scale=1.5).to_pil().convert('RGB')
            y = second[i].render(scale=1.5).to_pil().convert('RGB')
            check(a.name + f': page {i+1} pixels unchanged', x.size == y.size and x.tobytes() == y.tobytes())
            if i == 0 and a.name == 'invoice.pdf':
                y.save(root / 'invoice-search-repaired-page-1.png')

for name in ['invoice.pdf', 'invoice-100-lines-test-only.pdf', 'quotation-test-only.pdf',
             'receipt-test-only.pdf', 'tax-invoice-paid-test-only.pdf']:
    same_pixels(raw / name, repaired / name)
    with pdfium.PdfDocument(repaired / name) as document:
        for query in ['شركة', 'رواد', 'الضريبي', 'اللبن', 'العميل', 'الجوال',
                      'الاسم', '0512345678', '1009047542', '312329387200003', '00000042']:
            check(name + ': ordinary search ' + query, found(document, query))
        check(name + ': absent query control', not found(document, 'ROWAD_ABSENT_SEARCH_CONTROL'))

same_pixels(rendered / 'search-raw.pdf', rendered / 'search-normalized.pdf')
with pdfium.PdfDocument(rendered / 'search-raw.pdf') as original, pdfium.PdfDocument(rendered / 'search-normalized.pdf') as corrected:
    check('unmodified Chromium Arabic search defect reproduced', not found(original, 'الإبداع'))
    for query in ['مؤسسة', 'الإبداع', 'شركة', 'الطباعة', 'لوحات', 'إعلانية', 'معارض',
                  'فاتورة', 'العميل', 'المبلغ', 'الإجمالي', 'ضريبة', 'مستحق', 'مدفوع',
                  'ROWAD-SEARCH-2026', '0512345678', 'Q-00000042']:
        check('Arabic/LTR fixture: ordinary search ' + query, found(corrected, query))

failed = [r for r in results if not r['passed']]
record = dict(state='FAIL' if failed else 'PASS', checks=results,
              pdfiumVersion=str(pdfium.PDFIUM_INFO), queryReversal=False, queryNormalization=False,
              productionTouched=False, physicalPrinting='NOT RUN', browserViewerFind='NOT RUN',
              scriptSha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest())
(root / 'pdf-native-results.json').write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding='utf-8')
print(f"{len(results)-len(failed)} PASS, {len(failed)} FAIL; native Arabic search and pixel equivalence")
for failure in failed:
    print(failure['name'])
sys.exit(bool(failed))
