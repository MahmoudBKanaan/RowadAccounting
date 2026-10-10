"""Check real application PDFs; physical printed-sample acceptance is separate."""
from pathlib import Path
import sys, json, hashlib, unicodedata, re
from decimal import Decimal, ROUND_HALF_UP
from pypdf import PdfReader
import pdfplumber

root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/offline-documents').resolve(strict=True)
assert root.name==(root/'ROWAD_OFFLINE_DOCUMENTS.marker').read_text(encoding='utf-8-sig').strip()
read=lambda p:json.loads(p.read_text(encoding='utf-8-sig'))
expected=read(root/'offline-documents-expectations.json')
docs=read(root/'offline-documents-documents.json')
assert len(docs)==4
def compact(s):return re.sub(r'\s+','',unicodedata.normalize('NFKC',s))
checks=[]
def check(name,ok,details=None):checks.append(dict(name=name,state='PASS' if ok else 'FAIL',details=details))
money=lambda v:Decimal(v).quantize(Decimal('.01'),rounding=ROUND_HALF_UP)
gross=sum(money(i['unitGross'])*Decimal(i['quantity']) for i in expected['items'])
net=sum(money(money(i['unitGross'])*Decimal(i['quantity'])/Decimal('1.15')) for i in expected['items'])
check('independent Decimal line ledger', [gross,net,gross-net]==[money(expected[k]) for k in ['gross','net','vat']])
facts=[]
for d in docs:
    p=Path(d['downloadPath']);b=p.read_bytes()
    check(d['label']+' exact reviewed bytes', hashlib.sha256(b).hexdigest()==d['sha256'] and len(b)==d['bytes'])
    reader=PdfReader(p);pages=[compact(page.extract_text() or '') for page in reader.pages];alltext=''.join(pages)
    itemized=d['kind']!='partial'
    check(d['label']+' page count',len(pages)>=3 if itemized else len(pages)==1,len(pages))
    check(d['label']+' recoverable Unicode Arabic customer',compact(expected['customerArabic']) in alltext)
    check(d['label']+' intact Latin reference and phone',all(x in alltext for x in [expected['customerLatin'],expected['phone'],expected['orderNumber']]))
    check(d['label']+' A4 portrait boxes',all(abs(float(pg.mediabox.width)-595.276)<1 and abs(float(pg.mediabox.height)-841.89)<1 for pg in reader.pages))
    rowPages=[]
    if itemized:
        for it in expected['items']:
            indices=[j+1 for j,s in enumerate(pages) if it['marker'] in s]
            ends=[j+1 for j,s in enumerate(pages) if it['endMarker'] in s]
            check(d['label']+' complete unsplit row '+str(it['index']),len(indices)==1 and indices==ends,dict(start=indices,end=ends))
            check(d['label']+' recoverable Unicode full Arabic name '+str(it['index']),compact(it['name'].split(' '+str(it['index']).zfill(2))[0]) in alltext)
            check(d['label']+' row Latin label '+str(it['index']),'DESIGN-A'+str(it['index']).zfill(2) in alltext)
            rowPages.append(dict(index=it['index'],pages=indices))
        check(d['label']+' row order',re.findall(r'ROW\d{2}',alltext)==[it['marker'] for it in expected['items']])
        tablePages=sorted({n for r in rowPages for n in r['pages']})
        check(d['label']+' repeating Unicode table headers',all(compact('الصنف والوصف') in pages[n-1] and compact('سعر الوحدة') in pages[n-1] and expected['orderNumber'] in pages[n-1] for n in tablePages),tablePages)
        check(d['label']+' totals together on final page',all(expected[k] in pages[-1] for k in ['gross','net','vat']))
        check(d['label']+' Unicode page counters',all(compact('صفحة') in s for s in pages))
        footer='عرض سعر غير ضريبي' if d['kind']=='quotation' else 'نسخة داخلية لإدارة الطلبات' if d['kind']=='invoice' else 'نسخة داخلية غير مرتبطة بمنصة فاتورة'
        check(d['label']+' internal document scope',compact(footer) in pages[-1])
    else:
        check(d['label']+' installment balances',all(expected[k] in alltext for k in ['gross','initialInstallment','remaining']))
        check(d['label']+' installment scope',compact('ليس فاتورة ضريبية') in alltext)
    geometry=[]
    # One PDF point (0.353mm) tolerates renderer glyph advance bounds against
    # nominal 12mm CSS margins. Page clipping remains a separate strict check.
    with pdfplumber.open(p) as doc:
        for i,page in enumerate(doc.pages):
            chars=page.chars
            box=[min(c['x0'] for c in chars),min(c['top'] for c in chars),max(c['x1'] for c in chars),max(c['bottom'] for c in chars)] if chars else None
            # Footer counters are inside the bottom page margin. Stamp graphics are
            # assessed visually, not treated as body text or archived originals.
            check(d['label']+' no clipped text page '+str(i+1),bool(chars) and box[0]>=0 and box[1]>=0 and box[2]<=page.width+0.5 and box[3]<=page.height+0.5,box)
            check(d['label']+' 12mm lateral text margins page '+str(i+1),bool(chars) and box[0]>=12*72/25.4-1 and box[2]<=page.width-(12*72/25.4-1),box)
            geometry.append(dict(page=i+1,textBoxPoints=box,fontNames=sorted({c['fontname'] for c in chars}),width=page.width,height=page.height))
    facts.append(dict(label=d['label'],path=str(p),sha256=d['sha256'],kind=d['kind'],pages=len(pages),rowPages=rowPages,geometry=geometry))
    (root/(d['label']+'-extracted.txt')).write_text('\n\n'.join(unicodedata.normalize('NFKC',pg.extract_text() or '') for pg in reader.pages),encoding='utf-8')
out=dict(instruction=70,state='PASS' if all(c['state']=='PASS' for c in checks) else 'FAIL',checks=checks,passing=sum(c['state']=='PASS' for c in checks),failing=sum(c['state']=='FAIL' for c in checks),documents=facts,physicalPrintedSamples='NOT RUN',searchMethod='actual PDF Unicode text extraction with NFKC; visual joining separately reviewed',printerSettings='PENDING HUMAN INPUT',launchApproved=False)
(root/'offline-documents-pdf-regression.json').write_text(json.dumps(out,indent=2,ensure_ascii=False)+'\n',encoding='utf-8')
print(out['state'],out['passing'],'PASS',out['failing'],'FAIL; physical printed samples NOT RUN')
for c in checks:
    if c['state']=='FAIL':print(c['name'],c['details'])
sys.exit(0 if out['state']=='PASS' else 1)
