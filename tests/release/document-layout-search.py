"""Native PDFium search using ordinary logical Arabic queries, with no workaround."""
from pathlib import Path
import json, sys, hashlib
import pypdfium2 as pdfium

root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/document-layout').resolve(strict=True)
assert root.name==(root/'ROWAD_DOCUMENT_LAYOUT.marker').read_text(encoding='utf-8-sig').strip()
read=lambda p:json.loads(p.read_text(encoding='utf-8-sig'))
expected=read(root/'document-layout-expectations.json');documents=read(root/'document-layout-documents.json')
results=[]
def hits(doc,query):
    out=[]
    for n in range(len(doc)):
        page=doc[n];text=page.get_textpage();search=text.search(query)
        while True:
            found=search.get_next()
            if found is None:break
            out.append(dict(page=n+1,index=found[0],length=found[1]))
        search.close();text.close();page.close()
    return out
for d in documents:
    path=Path(d['downloadPath']);assert hashlib.sha256(path.read_bytes()).hexdigest()==d['sha256']
    doc=pdfium.PdfDocument(path)
    queries=[('Arabic','مؤسسة'),('Arabic','الإبداع'),('Arabic','شركة'),('Arabic','الطباعة'),('LTR',expected['phone']),('LTR',expected['customerLatin']),('LTR',expected['orderNumber']),('LTR',d['filename'])]
    if d['kind']!='partial':queries += [('Arabic','لوحات'),('Arabic','إعلانية'),('Arabic','معارض')]
    for kind,query in queries:
        found=hits(doc,query)
        results.append(dict(document=d['label'],kind=kind,query=query,state='PASS' if found else 'FAIL',hits=found,reversedQueryDiagnostic=hits(doc,query[::-1]) if kind=='Arabic' else None))
    absent=hits(doc,'ROWAD_ABSENT_SEARCH_CONTROL_69')
    results.append(dict(document=d['label'],kind='negative control',query='ROWAD_ABSENT_SEARCH_CONTROL_69',state='PASS' if not absent else 'FAIL',hits=absent))
    doc.close()
failed=[r for r in results if r['state']=='FAIL']
record=dict(instruction=69,state='FAIL' if failed else 'PASS',engine='PDFium FPDFText_FindStart/FindNext through pypdfium2',pdfiumVersion=str(pdfium.PDFIUM_INFO),wrapperVersion=str(pdfium.PYPDFIUM_INFO),queryNormalization=False,reversalUsedForAcceptance=False,results=results,passing=sum(r['state']=='PASS' for r in results),failing=len(failed),ordinaryArabicFailures=sum(r['kind']=='Arabic' for r in failed),physicalPrinting='NOT RUN',browserViewerFind='NOT RUN',launchApproved=False)
(root/'document-layout-native-search.json').write_text(json.dumps(record,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print(record['state'],record['passing'],'PASS',record['failing'],'FAIL;',record['ordinaryArabicFailures'],'ordinary Arabic search failures; physical printing NOT RUN')
sys.exit(1 if failed else 0)
