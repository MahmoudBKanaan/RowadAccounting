"""Read-only QA of actual app-generated PDF/ZIP bytes; never rewrites originals."""
from pathlib import Path
import collections,hashlib,json,re,subprocess,sys,unicodedata,zipfile
from io import BytesIO
from pypdf import PdfReader
from PIL import Image,ImageDraw
import pdfplumber

root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/report-output').resolve(strict=True)
assert (root/'ROWAD_REPORT_OUTPUT.marker').read_text(encoding='utf-8-sig').strip()==root.name
inventory=json.loads((root/'output-inventory.json').read_text(encoding='utf-8'))
qa=root/'pdf-qa';qa.mkdir(exist_ok=False)
poppler=Path(r'C:\Users\mbk73\.cache\codex-runtimes\codex-primary-runtime\dependencies\native\poppler\Library\bin')
def digest(p):
    with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def flat(s):return re.sub(r'\s+','',unicodedata.normalize('NFKC',str(s))).replace('\u200e','').replace('\u200f','')
def label(s):return flat(s).replace('(','').replace(')','')
results=[];issues=[];steps=[];images=[]
def problem(code,file,detail):issues.append({'id':code,'file':str(file),'detail':detail,'state':'OPEN'})
def call(argv):
    r=subprocess.run([str(v) for v in argv],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=90)
    steps.append({'command':[str(v) for v in argv],'nativeExit':r.returncode,'stdoutSha256':hashlib.sha256(r.stdout).hexdigest(),'stderr':r.stderr.decode('utf-8','replace')})
    assert r.returncode==0,'Poppler failed'

def inspect_pdf(path,record,rows,part=None):
    reader=PdfReader(path);assert reader.pages and not reader.is_encrypted
    page_text=[unicodedata.normalize('NFKC',p.extract_text() or '') for p in reader.pages]
    text='\n'.join(page_text);compact=flat(text)
    out={'name':record['name'],'path':str(path),'sha256':digest(path),'pages':len(reader.pages),'expectedRows':len(rows),'part':part,'pdfPoints':[list(map(float,p.mediabox)) for p in reader.pages],'checks':{},'warnings':[]}
    (qa/(path.stem+'.txt')).write_text(text,encoding='utf-8')
    catalog=reader.trailer['/Root'];active=[];links=[]
    if catalog.get('/OpenAction') or catalog.get('/AA'):active.append('catalog action')
    names=catalog.get('/Names')
    if names:
        names=names.get_object()
        if names.get('/JavaScript') or names.get('/EmbeddedFiles'):active.append('JavaScript/embedded files')
    fonts=set()
    for p in reader.pages:
        resources=p.get('/Resources').get_object()
        if resources.get('/Font'):
            for font in resources['/Font'].get_object().values():fonts.add(str(font.get_object().get('/BaseFont')))
        for annotation in p.get('/Annots',[]):
            a=annotation.get_object();action=a.get('/A')
            if action:
                action=action.get_object();kind=str(action.get('/S'))
                if kind in ['/JavaScript','/Launch','/SubmitForm','/ImportData']:active.append(kind)
                if kind=='/URI':links.append(str(action.get('/URI')))
    assert not active,active
    assert not any('formula.invalid' in x or x.lower().startswith(('javascript:','file:')) for x in links),links
    out['checks']['noActivePdfActions']=True;out['uriAnnotations']=links;out['fonts']=sorted(fonts)
    if record.get('expectedManifest'):
        m=record['expectedManifest'];assert label(m['title']) in label(text),'Missing Arabic report title'
        missing_labels=[c['label'] for c in m['columns'] if label(c['label']) not in label(text)]
        if missing_labels:problem('C103-L01',path,{'missingColumnLabels':missing_labels})
        missing_totals={field['key']:m['totals'][field['key']] for field in m['summaries'] if field['key'] in m['totals'] and not isinstance(m['totals'][field['key']],(dict,list)) and flat(m['totals'][field['key']]) not in compact}
        if missing_totals:problem('C103-N01',path,{'missingTotalText':missing_totals})
        out['checks']['arabicTitle']=True;out['checks']['summaryValuesPresent']=not missing_totals;out['checks']['columnLabelsPresent']=not missing_labels
        # Independent business identifiers, not PDF writer's own row-count claim.
        primary='number' if record.get('type')=='order-register' else 'taskNumber' if record.get('type')=='task-overview' else None
        if primary:
            missing=[str(r[primary]) for r in rows if flat(r[primary]) not in compact]
            if missing:problem('C103-R01',path,{'missingBusinessNumbers':missing[:20],'count':len(missing)})
            out['checks']['businessNumbersPresent']=not missing
        markers=[re.search(r'ROW103_\d{4}',str(r.get('customer',''))) for r in rows]
        markers=[m.group() for m in markers if m]
        missing_markers=[m for m in markers if compact.count(m)!=1]
        if missing_markers:problem('C103-R02',path,{'markersNotExactlyOnce':missing_markers[:20],'count':len(missing_markers)})
        out['checks']['rowMarkersExactlyOnce']=not missing_markers;out['markerCount']=len(markers)
        numeric=[]
        for row in rows:
            for col in m['columns']:
                value=row.get(col['key'])
                if (isinstance(value,(int,float)) and not isinstance(value,bool)) or (isinstance(value,str) and re.fullmatch(r'-?\d+\.\d+',value)):
                    if flat(value) not in compact:numeric.append({'key':col['key'],'value':value})
        if numeric:problem('C103-N02',path,{'missingNumericCells':numeric[:20],'count':len(numeric)})
        out['checks']['numericCellsPresent']=not numeric
        for row in rows:
            customer=str(row.get('customer',''));match=re.search(r'F103[A-H]',customer)
            if match:
                token=match.group()
                if token not in compact:problem('C103-F01',path,{'missingLiteralCustomerMarker':token})
                for word in ['SUM','HYPERLINK','alert(103)','1+1','1+2']:
                    if word in customer and word not in compact:problem('C103-F02',path,{'missingLiteralFormulaComponent':word})
                # Prefix position is bidirectional text, not a spreadsheet cell. Record
                # its observed characters without asserting spreadsheet evaluation.
                out.setdefault('literalCustomerInputs',[]).append(customer)
    for n in record.get('requiredNumbers',[]):
        if flat(n) not in compact:problem('C103-N03',path,{'missingDocumentNumber':n})
    if record.get('orderNumber') and flat(record['orderNumber']) not in compact:problem('C103-N04',path,{'missingOrderNumber':record['orderNumber']})
    if record.get('marker') and record['marker'] not in compact:problem('C103-F01',path,{'missingLiteralCustomerMarker':record['marker']})
    # Inspect all glyph geometry and every page, with contact sheets plus full-page
    # renders for human inspection. No clipping threshold is silently waived.
    with pdfplumber.open(path) as pdf:
        out_of_page=[];zero_chars=0
        for index,p in enumerate(pdf.pages,1):
            if not p.chars:zero_chars+=1
            for c in p.chars:
                if c.get('text','').strip() and (c['x0']<-1 or c['x1']>p.width+1 or c['top']<-1 or c['bottom']>p.height+1):out_of_page.append({'page':index,'text':c['text'],'box':[c['x0'],c['top'],c['x1'],c['bottom']]})
            p.close()
        if out_of_page:problem('C103-G01',path,{'glyphsOutsidePage':out_of_page[:20],'count':len(out_of_page)})
        out['checks']['allPagesHaveText']=zero_chars==0;out['checks']['allGlyphsInsidePage']=not out_of_page
    prefix=qa/path.stem;call([poppler/'pdftoppm.exe','-scale-to','1600','-png',path,prefix])
    rendered=sorted(qa.glob(path.stem+'-*.png'))
    assert len(rendered)==len(reader.pages)
    for index,png in enumerate(rendered,1):images.append({'path':str(png),'sha256':digest(png),'document':record['name'],'pdf':str(path),'page':index})
    out['renderedPages']=[str(x) for x in rendered];results.append(out)
    print(json.dumps({'pdf':record['name'],'part':part,'pages':len(reader.pages),'issuesSoFar':len(issues)}),flush=True)

for record in inventory:
    p=Path(record['path']);assert p.parent==root/'output' and digest(p)==record['sha256']
    if p.suffix=='.pdf':inspect_pdf(p,record,record.get('expectedRows',[]))
    else:
        assert p.suffix=='.zip';target=qa/p.stem;target.mkdir()
        with zipfile.ZipFile(p) as z:
            assert z.testzip() is None;m=json.loads(z.read('manifest.json'));assert m['complete'] and m['rowCount']==2001
            assert sum(x['rowCount'] for x in m['parts'])==2001 and m['pdfPartCount']==len(m['parts'])
            assert set(z.namelist())=={'manifest.json'}|{x['file'] for x in m['parts']}
            assert m['totals']==record['expectedManifest']['totals'] and m['totals']['gross']=='230115.00'
            (target/'manifest.json').write_bytes(z.read('manifest.json'))
            rows=record['expectedRows'];offset=0
            # SQL JSON aggregation is not ordered; use manifest's complete marker set
            # across the entire archive rather than pretending its order was known.
            all_text=''
            for part in m['parts']:
                assert part['firstRow']==offset+1 and part['lastRow']==offset+part['rowCount'];offset+=part['rowCount']
                data=z.read(part['file']);assert hashlib.sha256(data).hexdigest()==part['sha256']
                path=target/(p.stem+'-'+part['file']);path.write_bytes(data)
                inspect_pdf(path,record,[],part);all_text+='\n'.join(page.extract_text() or '' for page in PdfReader(path).pages)
            text=flat(all_text);bad=[f'ROW103_{n:04}' for n in range(1,2002) if text.count(f'ROW103_{n:04}')!=1]
            if bad:problem('C103-R02',p,{'archiveMarkersNotExactlyOnce':bad[:20],'count':len(bad)})
            expected_numbers=[r['number'] for r in rows];missing=[n for n in expected_numbers if n not in text]
            if missing:problem('C103-R01',p,{'archiveBusinessNumbersMissing':missing[:20],'count':len(missing)})

# Contact sheets permit an all-page visual scan; full1600px pages remain archived.
for start in range(0,len(images),12):
    group=images[start:start+12];sheet=Image.new('RGB',(1600,4*420),'#d4d4d4');draw=ImageDraw.Draw(sheet)
    for i,item in enumerate(group):
        im=Image.open(item['path']).convert('RGB');im.thumbnail((390,385))
        x=(i%4)*400;y=(i//4)*420;sheet.paste(im,(x+(400-im.width)//2,y+24));draw.text((x+4,y+4),f"{start+i+1}: {item['document'][:31]} p{item['page']}",fill='black')
    sheet.save(qa/f'contact-{start//12+1:02}.png')
proof={'instruction':103,'state':'PASS_AUTOMATED_PDF_CHECKS' if not issues else 'PARTIAL_PASS_OPEN_PDF_FINDINGS','pdfs':results,'renderedPages':images,'issues':issues,'steps':steps,'spreadsheetFormulaSafety':'NOT APPLICABLE: no supported spreadsheet export','humanVisualReview':'PENDING','productionTouched':False,'fullReleaseGate':'NOT RUN','launchApproved':False}
(root/'pdf-qa.json').write_text(json.dumps(proof,indent=2,ensure_ascii=False)+'\n',encoding='utf-8')
print(json.dumps({'state':proof['state'],'pdfs':len(results),'pages':len(images),'issues':len(issues)}))
sys.exit(0 if not issues else 1)
