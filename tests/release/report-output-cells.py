"""Independent PDF table-cell counts/numbers and contiguous UUID regression."""
from pathlib import Path
from collections import Counter
from decimal import Decimal
import hashlib,json,re,sys,unicodedata
import pdfplumber
from pypdf import PdfReader
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/report-output').resolve(strict=True)
assert (root/'ROWAD_REPORT_OUTPUT.marker').read_text(encoding='utf-8-sig').strip()==root.name
inventory=json.loads((root/'output-inventory.json').read_text(encoding='utf-8'))
def flat(s):return re.sub(r'\s+','',unicodedata.normalize('NFKC',str(s)))
def numeric(v):return not isinstance(v,bool) and (isinstance(v,(int,float)) or isinstance(v,str) and re.fullmatch(r'-?\d+\.\d+',v))
def decimal(v):return None if v is None or flat(v)=='—' else str(Decimal(flat(v)).normalize())
results=[];issues=[];total_cells=0
for record in inventory:
    if not record.get('expectedManifest') or Path(record['path']).suffix!='.pdf':continue
    path=Path(record['path']);assert hashlib.sha256(path.read_bytes()).hexdigest()==record['sha256']
    columns=record['expectedManifest']['columns'];expected=record['expectedRows'];actual=[]
    with pdfplumber.open(path) as pdf:
        for page in pdf.pages:
            for table in page.extract_tables():
                actual.extend(row for row in table if len(row)==len(columns)+1 and row[-1] and re.fullmatch(r'\d+',row[-1]))
            page.close()
    indices=[int(row[-1]) for row in actual]
    count_ok=indices==list(range(1,len(expected)+1))
    if not count_ok:issues.append({'id':'C103-R03','file':str(path),'expectedRows':len(expected),'actualIndices':indices,'state':'OPEN'})
    keys=[c['key'] for c in columns if any(numeric(r.get(c['key'])) for r in expected)]
    expected_numbers=Counter(tuple(decimal(r.get(k)) for k in keys) for r in expected)
    rows=[dict(zip([c['key'] for c in reversed(columns)],r[:-1])) for r in actual]
    actual_numbers=Counter(tuple(decimal(r.get(k)) for k in keys) for r in rows)
    numeric_ok=actual_numbers==expected_numbers;total_cells+=len(keys)*len(actual)
    if not numeric_ok:issues.append({'id':'C103-N05','file':str(path),'missingRowTuples':list((expected_numbers-actual_numbers).elements()),'extraRowTuples':list((actual_numbers-expected_numbers).elements()),'state':'OPEN'})
    # Every exported UUID is appended to the first data column. It must remain
    # contiguous and in its original order, including a leading digit run.
    text='\n'.join(p.extract_text() or '' for p in PdfReader(path).pages);compact=flat(text)
    if 'signedGross' in compact:
        issues.append({'id':'C103-L02','file':str(path),'summary':'Payment/refund part subtotal exposes internal signedGross instead of a readable Arabic label.','state':'OPEN'})
    missing=[str(r['id']) for r in expected if r.get('id') and str(r['id']) not in compact]
    if missing:issues.append({'id':'C103-B01','file':str(path),'summary':'UUID leading digits separate from the rest across the Arabic identifier label.','expectedUuids':missing,'state':'OPEN'})
    results.append({'name':record['name'],'sha256':record['sha256'],'expectedRows':len(expected),'actualRows':len(actual),'rowIndicesComplete':count_ok,'numericKeys':keys,'numericRowTuplesMatch':numeric_ok,'uuidContiguous':not missing,'uuidMissingCount':len(missing),'observedRows':rows})
out={'instruction':103,'state':'PASS' if not issues else 'PARTIAL_PASS_OPEN_PDF_FINDINGS','reports':len(results),'rows':sum(r['actualRows'] for r in results),'numericCells':total_cells,'results':results,'issues':issues,'productionTouched':False,'fullReleaseGate':'NOT RUN','launchApproved':False}
(root/'pdf-cells.json').write_text(json.dumps(out,indent=2,ensure_ascii=False)+'\n',encoding='utf-8')
print(json.dumps({k:out[k] for k in ['state','reports','rows','numericCells']}));print(json.dumps({'issueIds':sorted({i['id'] for i in issues}),'issueDocuments':len(issues)}))
sys.exit(0 if not issues else 1)
