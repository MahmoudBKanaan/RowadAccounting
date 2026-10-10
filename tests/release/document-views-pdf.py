"""Separate archived-original integrity from derived content/status acceptance."""
from pathlib import Path
import sys,json,hashlib,unicodedata,zlib
from collections import Counter
from pypdf import PdfReader
from PIL import Image
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path(r'C:\RowadBuildCache\disposable\document-views')
assert root.name==(root/'ROWAD_DOCUMENT_VIEWS.marker').read_text(encoding='utf-8-sig').strip()
read=lambda p:json.loads(Path(p).read_text(encoding='utf-8-sig'))
sha=lambda p:hashlib.sha256(Path(p).read_bytes()).hexdigest()
colors={'PENDING_PAYMENT':((255,244,206),(119,84,13)),'PARTIALLY_PAID':((231,240,255),(30,74,130)),'PAID':((230,246,239),(23,106,74)),'REFUNDED':((255,243,244),(141,38,54))}
def status_image(x):
 # Decode PDFBox's PNG-predicted image stream independently. This runtime's
 # pypdf image convenience path leaves these indirect DecodeParms unapplied.
 assert x['/Filter']=='/FlateDecode' and x['/ColorSpace']=='/DeviceRGB' and x['/BitsPerComponent']==8
 parms=x['/DecodeParms'].get_object();assert parms['/Predictor']==15 and parms['/Colors']==3 and parms['/Columns']==1000
 encoded=zlib.decompress(x._data);stride=3000;assert len(encoded)==140*(stride+1)
 rows=[];previous=bytearray(stride)
 for y in range(140):
  kind=encoded[y*(stride+1)];row=bytearray(encoded[y*(stride+1)+1:(y+1)*(stride+1)]);assert 0<=kind<=4
  for i in range(stride):
   left=row[i-3] if i>=3 else 0;up=previous[i];upper_left=previous[i-3] if i>=3 else 0
   if kind==1:add=left
   elif kind==2:add=up
   elif kind==3:add=(left+up)//2
   elif kind==4:
    estimate=left+up-upper_left;dl,du,dc=abs(estimate-left),abs(estimate-up),abs(estimate-upper_left);add=left if dl<=du and dl<=dc else up if du<=dc else upper_left
   else:add=0
   row[i]=(row[i]+add)&255
  rows.append(bytes(row));previous=row
 rgb=Image.frombytes('RGB',(1000,140),b''.join(rows));mask=x['/SMask'].get_object();assert mask['/ColorSpace']=='/DeviceGray' and mask['/BitsPerComponent']==8
 alpha=mask.get_data();assert len(alpha)==140000
 rgba=rgb.convert('RGBA');rgba.putalpha(Image.frombytes('L',(1000,140),alpha));white=Image.new('RGBA',rgba.size,'white');white.alpha_composite(rgba)
 return white.convert('RGB')
originals=read(root/'document-views-originals.json');views=read(root/'document-views-derived.json');db=read(root/'document-views-final-database.json');byid={a['id']:a for a in originals};pdfs=[];badges={}
assert len(originals)==6 and len(views)==31
def check_pdf(path,number,state=None):
 reader=PdfReader(path);text=unicodedata.normalize('NFKC','\n'.join(page.extract_text() or '' for page in reader.pages));assert len(reader.pages)>0 and number in text
 result=[]
 for page in reader.pages:
  objects=page['/Resources'].get('/XObject',{});objects=objects.get_object() if hasattr(objects,'get_object') else objects
  stamps=[x.get_object() for x in objects.values() if x.get_object().get('/Subtype')=='/Image' and x.get_object().get('/Width')==1000 and x.get_object().get('/Height')==140]
  assert len(stamps)==(1 if state else 0)
  if state:
   im=status_image(stamps[0]);counts=Counter(im.getdata());bg,fg=colors[state];assert counts[bg]>80000 and counts[fg]>500
   digest=hashlib.sha256(im.tobytes()).hexdigest();assert state not in badges or badges[state]==digest;badges[state]=digest;result.append(digest)
 return {'pages':len(reader.pages),'expectedNumber':number,'state':state,'textSha256':hashlib.sha256(text.encode()).hexdigest(),'badgePixelSha256':result},text
for a in originals:
 for f in a['files'].values():assert sha(f['path'])==f['sha256'] and Path(f['path']).stat().st_size==f['bytes']
 row=next(x for x in db[a['kind']] if x['id']==a['id']);assert row['snapshot_json']==a['snapshot'] and row['pdf_sha256']==row['pdfSha256']==a['storedPdfSha256']
 assert hashlib.sha256(row['snapshot_html'].encode()).hexdigest()==a['files']['original.html']['sha256']
 number=a['number'] if a['template'].startswith(('invoice-','receipt-','installment-')) else 'TI-'+a['snapshot']['order']['number']
 fact,text=check_pdf(a['files']['original.pdf']['path'],number);pdfs.append({'kind':'archived original','documentId':a['id'],**fact})
for v in views:
 assert 'derivedHashEqualsOriginal' not in v and 'archivedOriginalSha256' not in v
 assert sha(v['downloadPath'])==v['sha256'] and Path(v['downloadPath']).stat().st_size==v['bytes'];a=byid[v['archivedOriginalId']];assert a['id']==v['documentId']
 fact,text=check_pdf(v['downloadPath'],v['filename'],v['state']);assert a['snapshot']['order']['number'] in text and a['snapshot']['order']['totals']['gross'] in text
 if a['template'].startswith('receipt-v'):assert 'TI-'+a['snapshot']['order']['number'] in text and '1010101010' in text and '310000000000003' in text
 assert '2020202020' not in text and '320000000000003' not in text
 pdfs.append({'kind':'derived download','documentId':a['id'],'downloadSha256':v['sha256'],**fact})
assert set(badges)==set(colors)
facts={'instruction':68,'state':'PASS_SEPARATE_ORIGINAL_AND_DERIVED_PDF_CHECKS','archivedOriginals':6,'originalFilesRehashed':18,'derivedDownloads':31,'pages':sum(x['pages'] for x in pdfs),'statusBadgePixelSha256':badges,'originalHashComparedToEachDownload':False,'pdfs':pdfs,'physicalPrinting':'NOT RUN'}
(root/'document-views-pdf-regression.json').write_text(json.dumps(facts,indent=2)+'\n',encoding='utf-8');print('PASS separate original hashes and 31 derived PDF content/status checks')
