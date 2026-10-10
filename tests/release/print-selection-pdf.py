"""Read the actual downloaded PDF. Preserve original bytes and all page content."""
from pathlib import Path
import hashlib,json,sys
from pypdf import PdfReader
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/print-selection').resolve(strict=True)
assert root.name==(root/'ROWAD_PRINT_SELECTION.marker').read_text(encoding='utf-8-sig').strip()
path=Path(sys.argv[2]).resolve(strict=True);assert path.parent==root and path.suffix=='.pdf'
reader=PdfReader(path);text='\n'.join(p.extract_text() or '' for p in reader.pages).rstrip()+'\n'
facts=dict(path=str(path),bytes=path.stat().st_size,sha256=hashlib.sha256(path.read_bytes()).hexdigest(),pages=len(reader.pages),text=text,textSha256=hashlib.sha256(text.encode()).hexdigest(),imageSha256=[hashlib.sha256(i.data).hexdigest() for p in reader.pages for i in p.images],pypdfVersion=__import__('pypdf').__version__)
path.with_suffix('.pdf-facts.json').write_text(json.dumps(facts,indent=2)+'\n',encoding='utf-8');print(json.dumps(facts))
