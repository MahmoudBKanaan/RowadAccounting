"""Inspect retained originals/copies independently; never manufacture a PDF."""
from pathlib import Path
import hashlib,json,sys
from pypdf import PdfReader
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/agency-jobs').resolve(strict=True)
assert root.name==(root/'ROWAD_AGENCY_JOBS.marker').read_text(encoding='utf-8-sig').strip()
path=Path(sys.argv[2]).resolve(strict=True);assert path.parent==root and path.suffix=='.pdf'
reader=PdfReader(path);text='\n'.join(p.extract_text() or '' for p in reader.pages).rstrip()+'\n'
images=[hashlib.sha256(i.data).hexdigest() for page in reader.pages for i in page.images]
facts=dict(path=str(path),bytes=path.stat().st_size,sha256=hashlib.sha256(path.read_bytes()).hexdigest(),pages=len(reader.pages),arabicCodePoints=sum(1 for c in text if "\u0600"<=c<="\u06ff"),text=text,textSha256=hashlib.sha256(text.encode()).hexdigest(),imageSha256=images,pypdfVersion=__import__('pypdf').__version__)
path.with_suffix('.pdf-facts.json').write_text(json.dumps(facts,indent=2)+'\n',encoding='utf-8')
print(json.dumps(facts))
