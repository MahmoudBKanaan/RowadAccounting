"""Safety/repeatability tests for a read-only setup planner; no production approval."""
from pathlib import Path
from copy import deepcopy
import argparse,hashlib,importlib.util,json,tempfile,unittest,uuid

repo=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('setup_plan',repo/'deployment/scripts/prepare-business-setup.py')
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
cid=str(uuid.uuid4());uid=str(uuid.uuid5(m.NS,'item:AA01'));rid=str(uuid.uuid4());staff=str(uuid.uuid4())
item={'id':uid,'sourceCode':'AA01','nameAr':'test','categoryId':cid,'kind':'PRODUCT','unit':'القطعة','grossPrice':'70.00','active':True,'version':0,
 'descriptionAr':'test','materialAr':'test','deliveryHours':24,'warrantyAr':'test'}
baseline={'schemaVersion':1,'categories':[{'id':cid,'code':'TEST','nameAr':'category','active':True,'version':0}],'items':[item],'options':[]}
book={'items':[dict(item,category='category',options=[])],'formulaCells':[]}
company={k:'test' for k in m.COMPANY};company['version']=0
company.update(commercialRegistration='1009047542',vatRegistration='312329387200003')
snapshot={'schemaVersion':1,'company':company,'roles':[{'id':rid,'code':'EMPLOYEE'}],
 'users':[{'id':staff,'username':'staff01','displayName':'Staff','active':True,'roleIds':[rid],'version':0}]}
draft={'schemaVersion':1,'company':{'expectedVersion':0,'fields':{k:company[k] for k in m.COMPANY}},
 'users':[dict(snapshot['users'][0],expectedVersion=0)],'catalogEdits':[],'expectedCounts':None,'priceExamples':[],'approval':None}
del draft['users'][0]['version']

class PlannerGuards(unittest.TestCase):
 def run_plan(self,current=None,setup=None,desired=None,workbook=None):return m.review(workbook or book,baseline,current or deepcopy(baseline),setup or deepcopy(snapshot),desired or deepcopy(draft))
 def test_identical_rerun_proposes_no_writes_or_duplicates(self):
  a=self.run_plan();b=self.run_plan();self.assertEqual(a,b);self.assertEqual(a['actions'],[]);self.assertFalse(a['applySupported']);self.assertFalse(a['businessWrites'])
 def test_missing_target_remains_blocked(self):
  r=m.review(book,baseline);self.assertIsNone(r['currentCounts']);self.assertIsNone(r['currentEditedValues']);self.assertTrue(r['blockers'])
 def test_edited_price_is_reported_not_reset(self):
  c=deepcopy(baseline);c['items'][0].update(grossPrice='81.00',version=1);r=self.run_plan(current=c);self.assertEqual(r['currentEditedValues'][0]['fields']['grossPrice']['after'],'81.00');self.assertEqual(r['actions'],[])
 def test_seed_code_cannot_move_to_other_uuid(self):
  c=deepcopy(baseline);c['items'][0]['id']=str(uuid.uuid4())
  with self.assertRaises(ValueError):self.run_plan(current=c)
 def test_duplicate_source_codes_rejected(self):
  c=deepcopy(baseline);c['items'].append(dict(item,id=str(uuid.uuid4())))
  with self.assertRaises(ValueError):self.run_plan(current=c)
 def test_duplicate_workbook_codes_rejected(self):
  b=deepcopy(book);b['items'].append(deepcopy(b['items'][0]))
  with self.assertRaises(ValueError):self.run_plan(workbook=b)
 def test_new_workbook_code_requires_review_never_creates(self):
  b=deepcopy(book);b['items'][0]['sourceCode']='AA99';r=self.run_plan(workbook=b);self.assertEqual(r['workbookReconciliation']['automaticCreates'],0);self.assertTrue(r['workbookReconciliation']['newCodes'])
 def test_unit_and_price_differences_are_explicit(self):
  b=deepcopy(book);b['items'][0].update(unit='المتر المربع',grossPrice='10.00');r=self.run_plan(workbook=b);self.assertEqual({x['field'] for x in r['workbookReconciliation']['differences']},{'unit','grossPrice'})
 def test_decimal_scale_is_not_an_edit(self):
  d=deepcopy(draft);d['catalogEdits']=[{'id':uid,'sourceCode':'AA01','expectedVersion':0,'fields':{'grossPrice':'70'}}];self.assertEqual(self.run_plan(desired=d)['actions'],[])
 def test_version_bound_existing_update(self):
  d=deepcopy(draft);d['catalogEdits']=[{'id':uid,'sourceCode':'AA01','expectedVersion':0,'fields':{'grossPrice':'81.00'}}];a=self.run_plan(desired=d)['actions'];self.assertEqual(len(a),1);self.assertEqual(a[0]['type'],'REVIEW_EXISTING_CATALOG_PUT');self.assertEqual(a[0]['ifMatch'],0)
 def test_stale_or_missing_catalog_never_recreated(self):
  for change in [{'id':str(uuid.uuid4())},{'expectedVersion':1},{'sourceCode':'AA99'}]:
   d=deepcopy(draft);e={'id':uid,'sourceCode':'AA01','expectedVersion':0,'fields':{'grossPrice':'81.00'}};e.update(change);d['catalogEdits']=[e]
   with self.subTest(change=change),self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_options_are_not_silently_imported(self):
  d=deepcopy(draft);d['catalogEdits']=[{'id':uid,'sourceCode':'AA01','expectedVersion':0,'fields':{'options':[]}}]
  with self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_no_history_opening_balances_password_inputs(self):
  for key in ['openingBalances','history','password','passwordHash','receipts','orders']:
   d=deepcopy(draft);d[key]=[]
   with self.subTest(key=key),self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_current_exports_reject_credential_fields(self):
  s=deepcopy(snapshot);s['users'][0]['passwordHash']='forbidden'
  with self.assertRaises(ValueError):self.run_plan(setup=s)
 def test_equivalent_username_is_not_created_twice(self):
  d=deepcopy(draft);d['users'][0].update(id=None,username=' STAFF٠۱ ');r=self.run_plan(desired=d);self.assertFalse(any('CREATE' in x['type'] for x in r['actions']))
 def test_duplicate_normalized_roster_rejected(self):
  d=deepcopy(draft);d['users'].append(dict(d['users'][0],id=None,username='STAFF٠١'))
  with self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_staff_uuid_username_collision_rejected(self):
  s=deepcopy(snapshot);s['users'].append(dict(s['users'][0],id=str(uuid.uuid4()),username='staff02'));d=deepcopy(draft);d['users'][0]['username']='staff02'
  with self.assertRaises(ValueError):self.run_plan(setup=s,desired=d)
 def test_unknown_role_is_not_granted(self):
  d=deepcopy(draft);d['users'][0]['roleIds']=[str(uuid.uuid4())]
  with self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_stale_company_and_staff_refuse(self):
  for field in ['company','users']:
   d=deepcopy(draft);(d[field] if field=='company' else d[field][0])['expectedVersion']=1
   with self.subTest(field=field),self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_counts_are_exact_not_approximate(self):
  d=deepcopy(draft);d['expectedCounts']={k:m.catalog.summary(baseline)[k] for k in ['categories','items','options','activeItems','selectableItems','inactiveItems','unpricedItems']};d['expectedCounts']['items']=2;r=self.run_plan(desired=d);self.assertFalse(r['countReconciliation']['items']['matches'])
 def test_missing_formula_recalculation_is_visible(self):
  b=deepcopy(book);b['formulaCells']=['H2'];self.assertTrue(any('cached formulas' in x for x in self.run_plan(workbook=b)['blockers']))
 def test_prices_tie_to_retained_response_and_detect_difference(self):
  with tempfile.TemporaryDirectory(prefix='rowad-179-price-') as root:
   p=Path(root)/'preview.json';p.write_text(json.dumps({'netAmount':'60.87','vatAmount':'9.13','grossTotal':'70.00'}))
   e={'jobReference':'synthetic-test-only','sourceCode':'AA01','id':uid,'version':0,'expected':{'netAmount':'60.87','vatAmount':'9.13','grossTotal':'70.00'},'previewEvidencePath':str(p),'previewEvidenceSha256':hashlib.sha256(p.read_bytes()).hexdigest()}
   self.assertTrue(m.reconcile_price_examples([e],baseline)[0]['matches']);e['expected']={'netAmount':'70.43','vatAmount':'10.57','grossTotal':'81.00'};self.assertFalse(m.reconcile_price_examples([e],baseline)[0]['matches'])
   p.write_text('{}')
   with self.assertRaises(ValueError):m.reconcile_price_examples([e],baseline)
 def test_catalog_active_without_price_is_refused(self):
  d=deepcopy(draft);d['catalogEdits']=[{'id':uid,'sourceCode':'AA01','expectedVersion':0,'fields':{'grossPrice':None}}]
  with self.assertRaises(ValueError):self.run_plan(desired=d)
 def test_business_setup_is_never_approved_by_a_field(self):
  d=deepcopy(draft);d['approval']={'approvedBy':'SYNTHETIC'};r=self.run_plan(desired=d);self.assertEqual(r['ownerApproval'],'PENDING');self.assertFalse(r['applySupported'])
 def test_secrets_in_nested_inputs_refused_without_target(self):
  d=deepcopy(draft);d['users'][0]['password']='forbidden'
  with self.assertRaises(ValueError):m.review(book,baseline,desired=d)

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--result-path',type=Path);a=p.parse_args()
 suite=unittest.defaultTestLoader.loadTestsFromTestCase(PlannerGuards)
 result=unittest.TextTestRunner(verbosity=2).run(suite)
 if a.result_path:a.result_path.write_text(json.dumps({'instruction':179,'state':'PASS_SCOPED_PLANNER_GUARDS' if result.wasSuccessful() else 'FAIL','tests':result.testsRun,'failures':len(result.failures),'errors':len(result.errors),'skips':len(result.skipped),'actualBusinessImportExecuted':False,'launchApproved':False},indent=2)+'\n')
 raise SystemExit(0 if result.wasSuccessful() else 1)
