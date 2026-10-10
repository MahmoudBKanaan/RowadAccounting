"""Combine executed API, PDF, cell and visual evidence; API PASS alone is insufficient."""
from pathlib import Path
import hashlib,json,sys
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/report-output').resolve(strict=True)
assert (root/'ROWAD_REPORT_OUTPUT.marker').read_text(encoding='utf-8-sig').strip()==root.name
def read(name):return json.loads((root/name).read_text(encoding='utf-8-sig'))
run=read('result.json');qa=read('pdf-qa.json');cells=read('pdf-cells.json');visual=read('visual-review.json')
assert run['instruction']==103 and run['result']=='PASS' and run['proxy']['passingCases']==22 and run['proxy']['failingCases']==0
assert run['source']['unchanged'] and run['source']['productionInputCount']==556
assert run['proxy']['ownedResourcesRemoved'] and run['proxy']['existingResourcesUnchanged'] and run['proxy']['syntheticCredentialAndTlsFilesRemoved']
assert not run['productionTouched'] and not run['proxy']['productionTouched'] and not run['launchApproved']
assert len(qa['pdfs'])==22 and len(qa['renderedPages'])==97 and cells['reports']==16 and cells['rows']==57
assert visual['state'] in ['COMPLETED','COMPLETED_WITH_OPEN_FINDINGS'] and visual['scope']['allPageContactReview']==97
for artifact in read('output-inventory.json'):
    p=Path(artifact['path']);assert p.parent==root/'output' and hashlib.sha256(p.read_bytes()).hexdigest()==artifact['sha256']
for rendered in qa['renderedPages']+visual['contactImages']+visual['fullImages']:
    p=Path(rendered['path']);assert p.parent==root/'pdf-qa' and hashlib.sha256(p.read_bytes()).hexdigest()==rendered['sha256']
issues=qa['issues']+cells['issues']+visual['findings'];ids=sorted({x['id'] for x in issues})
for file in ['result.json','pdf-qa.json','pdf-cells.json','visual-review.json','output-inventory.json']:assert (root/file).is_file()
out={'instruction':103,'name':'report-output','result':'FAIL' if issues else 'PASS','qualification':'PARTIAL_PASS_OPEN_PDF_FINDINGS' if issues else 'PASS_SCOPED',
 'apiCasesPassed':22,'pdfFiles':22,'renderedPages':97,'checkedTableRows':57,'checkedNumericCells':cells['numericCells'],'multipartUniqueRows':2001,'findings':ids,
 'spreadsheetFormulaSafety':'NOT APPLICABLE: no implemented spreadsheet export','apiOnlyEvidenceSufficient':False,
 'productionTouched':False,'fullReleaseGate':'NOT RUN','installedAcceptance':'NOT RUN','launchApproved':False,
 'inputs':[{'path':str(root/f),'sha256':hashlib.sha256((root/f).read_bytes()).hexdigest()} for f in ['result.json','pdf-qa.json','pdf-cells.json','visual-review.json','output-inventory.json']]}
(root/'qualification.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8')
print(json.dumps(out));sys.exit(1 if issues else 0)
