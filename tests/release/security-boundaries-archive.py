"""Inspect actual compressed entries for synthetic secrets; stdin values never printed."""
import sys, json, zipfile, io, hashlib
from pathlib import Path
secrets=json.loads(sys.stdin.read())
assert secrets and all(isinstance(s,str) and len(s)>=8 for s in secrets)
needles=[s.encode('utf-8') for s in secrets]
counts={'archives':0,'entries':0,'expandedBytes':0,'matches':0}
def scan(data,depth=0,is_archive=True):
    assert depth<=5
    if is_archive:
        counts['archives']+=1
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            for entry in archive.infolist():
                if entry.is_dir():continue
                assert entry.file_size<256*1024*1024
                value=archive.read(entry);counts['entries']+=1;counts['expandedBytes']+=len(value)
                assert counts['expandedBytes']<3*1024*1024*1024
                # Compiled ZipFile classes contain ZIP signatures as constants;
                # those class bytes are not nested archives. Expand declared
                # archive entries and inspect every other entry as raw bytes.
                scan(value,depth+1,entry.filename.lower().endswith(('.jar','.zip')))
    else:
        counts['matches']+=sum(n in data for n in needles)
# A nested positive control verifies expansion and detection, without writing secrets.
leaf=io.BytesIO()
with zipfile.ZipFile(leaf,'w',zipfile.ZIP_DEFLATED) as z:z.writestr('canary.txt',needles[0])
outer=io.BytesIO()
with zipfile.ZipFile(outer,'w',zipfile.ZIP_DEFLATED) as z:z.writestr('inside.jar',leaf.getvalue())
scan(outer.getvalue());assert counts['archives']==2 and counts['matches']>=1
counts={'archives':0,'entries':0,'expandedBytes':0,'matches':0}
p=Path(sys.argv[1]);scan(p.read_bytes());assert counts['archives']>1 and counts['entries']>100
print(json.dumps(dict(state='PASS' if counts['matches']==0 else 'FAIL',path=str(p),sha256=hashlib.sha256(p.read_bytes()).hexdigest(),nestedPositiveControl=True,**counts)))
sys.exit(0 if counts['matches']==0 else 1)
