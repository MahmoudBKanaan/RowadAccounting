from pathlib import Path
import hashlib,json,sys,zipfile
p=Path(sys.argv[1]).resolve(strict=True)
root=p.parent;assert root.parent==Path('C:/RowadBuildCache/disposable/report-export').resolve(strict=True)
assert root.name==(root/'ROWAD_REPORT_EXPORT.marker').read_text(encoding='utf-8-sig').strip()
with zipfile.ZipFile(p) as z:
    assert z.testzip() is None
    m=json.loads(z.read('manifest.json'));assert m['complete'] and m['rowCount']==2001 and m['pdfPartCount']==2
    assert set(z.namelist())=={'part-001.pdf','part-002.pdf','manifest.json'}
    assert [a['rowCount'] for a in m['parts']]==[2000,1]
    assert [a['firstRow'] for a in m['parts']]==[1,2001] and [a['lastRow'] for a in m['parts']]==[2000,2001]
    for a in m['parts']:
        data=z.read(a['file']);assert data.startswith(b'%PDF-');assert hashlib.sha256(data).hexdigest()==a['sha256']
    assert m['totals']['orderCount']==2001 and m['totals']['gross']=='230115.00'
print(json.dumps({'state':'PASS','manifest':m,'zipSha256':hashlib.sha256(p.read_bytes()).hexdigest(),'bytes':p.stat().st_size}))
