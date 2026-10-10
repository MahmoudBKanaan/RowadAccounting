"""Prepare repeatable company/staff/catalog review evidence; never connect or import.

Use complete read-only exports from one approved target. Workbook caches are
source observations, not proof that Excel recalculated them. No history/balance
input, seed recreation, password input, SQL output or automatic write mode exists.
"""
from pathlib import Path
from decimal import Decimal, ROUND_HALF_UP
import argparse
import hashlib
import importlib.util
import json
import re
import unicodedata
import uuid

spec = importlib.util.spec_from_file_location('catalog_review', Path(__file__).with_name('reconcile-commercial-catalog.py'))
catalog = importlib.util.module_from_spec(spec)
spec.loader.exec_module(catalog)
NS = uuid.UUID('bb4e4dd6-9e16-4396-bcf4-4338bde430a1')
COMPANY = ('legalName','commercialRegistration','vatRegistration','address','phone','email','website')
ITEM = ('nameAr','categoryId','kind','unit','grossPrice','active')
HEADERS = {'category':'فئة المنتج','sourceCode':'رمز المنتج','nameAr':'اسم المنتج',
 'descriptionAr':'وصف المنتج','materialAr':'خامة المنتج','kind':'نوع الإستلام',
 'unit':'وحدة التسعير','grossPrice':'سعر الوحدة','deliveryHours':'وقت التسليم المتوقع بالساعة',
 'warrantyAr':'مدة الضمان'}

def identifier(value):
    if not isinstance(value,str) or str(uuid.UUID(value)) != value: raise ValueError('Canonical UUID required')
    return value

def normalized_username(value):
    if not isinstance(value,str): raise ValueError('Username required')
    value = value.strip().translate(str.maketrans('٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹','01234567890123456789'))
    value = unicodedata.normalize('NFKC',value).lower()
    if not 3 <= len(value) <= 64 or not value[0].isalnum() or not value[-1].isalnum(): raise ValueError('Invalid username')
    if any(not c.isalnum() and c not in '._-@' for c in value): raise ValueError('Invalid username')
    if '@' in value:
        if value.count('@') != 1 or '..' in value or '.@' in value or '@.' in value or '.' not in value.split('@')[1]: raise ValueError('Invalid email username')
    return value

def workbook_inventory(path):
    # Read only. Header mapping prevents silently interpreting the old column order.
    from openpyxl import load_workbook
    values=load_workbook(path,read_only=True,data_only=True)
    formulas=load_workbook(path,read_only=True,data_only=False)
    try:
        sheet=values.active; source=formulas[sheet.title]
        headers=[str(c.value).strip() if c.value is not None else '' for c in sheet[1]]
        def col(label):
            if headers.count(label)!=1: raise ValueError('Missing/ambiguous workbook header: '+label)
            return headers.index(label)+1
        mapping={key:col(label) for key,label in HEADERS.items()}
        result=[]; caches=[]
        for row in range(2,sheet.max_row+1):
            if all(sheet.cell(row,c).value is None for c in range(1,sheet.max_column+1)): continue
            item={key:sheet.cell(row,c).value for key,c in mapping.items()}
            for key in ['category','sourceCode','nameAr','unit']:
                if not isinstance(item[key],str) or not item[key].strip(): raise ValueError('Missing workbook identity/unit')
                item[key]=item[key].strip()
            if item['kind'] not in ['منتج','خدمة']: raise ValueError('Unknown workbook kind')
            item['kind']='SERVICE' if item['kind']=='خدمة' else 'PRODUCT'
            price=catalog.decimal(str(item['grossPrice']))
            if not 0 < price <= Decimal('1000000') or price.as_tuple().exponent < -2: raise ValueError('Invalid workbook price')
            item['grossPrice']=format(price,'.2f');item['row']=row;item['options']=[]
            if type(item['deliveryHours']) is not int or item['deliveryHours']<0: raise ValueError('Invalid delivery hours')
            for pos in (1,2,3):
                start=col(f'خاصية {pos}')
                if headers[start:start+2] != ['سعر الخاصية للوحدة','سعر الخاصية للمنتج']: raise ValueError('Unexpected option group headers')
                label,unit,product=[sheet.cell(row,start+offset).value for offset in range(3)]
                if not label: continue
                rule=None;value=None
                if isinstance(unit,(int,float,Decimal)) and not isinstance(unit,bool): rule='UNIT_ADD';value=str(unit)
                elif isinstance(product,(int,float,Decimal)) and not isinstance(product,bool):
                    rule='UNIT_REPLACE' if str(label).strip().startswith(('مقاس','كبير')) else 'ITEM_ADD';value=str(product)
                elif any(isinstance(x,str) and '50%' in x for x in [unit,product]):
                    text=unit if isinstance(unit,str) and '50%' in unit else product
                    rule='PERCENT';value='-50' if 'ينزل' in text else '50'
                if rule is None:
                    if item['sourceCode'] != 'AA54': raise ValueError('Unpriced/unrecognized workbook option')
                    item['options'].append({'position':pos,'labelAr':str(label).strip(),'omittedByExistingAA54SeedPolicy':True});continue
                item['options'].append({'position':pos,'labelAr':str(label).strip(),'priceRule':rule,
                    'priceValue':format(catalog.decimal(value),'.2f'),'groupKey':'SIZE' if rule=='UNIT_REPLACE' else None})
            for c in source[row]:
                if c.data_type=='f':
                    cached=sheet.cell(row,c.column)
                    if cached.value is None or cached.data_type=='e': raise ValueError('Missing/error cached workbook formula: '+c.coordinate)
                    caches.append(c.coordinate)
            result.append(item)
        codes=[x['sourceCode'] for x in result]
        if len(codes)!=len(set(codes)): raise ValueError('Duplicate workbook source code')
        return {'sheet':sheet.title,'items':result,'formulaCells':caches,'nativeRecalculationVerified':False}
    finally: values.close();formulas.close()

def workbook_reconciliation(workbook,baseline):
    catalog.validate(baseline)
    items={x['sourceCode']:x for x in baseline['items'] if x['sourceCode'] is not None}
    categories={x['id']:x for x in baseline['categories']}
    differences=[];codes=set();option_count=0
    for row in workbook['items']:
        code=row['sourceCode']
        if code in codes: raise ValueError('Duplicate workbook source code')
        codes.add(code);existing=items.get(code)
        if existing is None:
            differences.append({'sourceCode':code,'action':'UNMAPPED_CODE_REVIEW_NO_CREATE'});continue
        if existing['id'] != str(uuid.uuid5(NS,'item:'+code)): raise ValueError('Seed code/UUID identity conflict')
        for key in ['nameAr','kind','unit','grossPrice','descriptionAr','materialAr','deliveryHours','warrantyAr']:
            before=existing[key];after=row[key]
            # Generated seed used str(None) for textual optional cells.
            if key in ['descriptionAr','materialAr','warrantyAr'] and after is None: after='None'
            equal=catalog.decimal(before)==catalog.decimal(after) if key=='grossPrice' else before==after
            if not equal: differences.append({'sourceCode':code,'field':key,'seed':before,'workbook':after})
        if categories[existing['categoryId']]['nameAr'] != row['category']:
            differences.append({'sourceCode':code,'field':'categoryName','seed':categories[existing['categoryId']]['nameAr'],'workbook':row['category']})
        for option in row.get('options',[]):
            if option.get('omittedByExistingAA54SeedPolicy'): continue
            option_count+=1
            oid=str(uuid.uuid5(NS,f"option:{code}:{option['position']}"))
            found=next((x for x in baseline['options'] if x['id']==oid),None)
            if found is None: differences.append({'sourceCode':code,'optionId':oid,'action':'MISSING_SEEDED_OPTION_REVIEW'});continue
            for field in ['position','labelAr','priceRule','priceValue','groupKey']:
                equal=catalog.decimal(found[field])==catalog.decimal(option[field]) if field=='priceValue' else found[field]==option[field]
                if not equal: differences.append({'sourceCode':code,'optionId':oid,'field':field,'seed':found[field],'workbook':option[field]})
    for code in sorted(items.keys()-codes): differences.append({'sourceCode':code,'action':'SEEDED_CODE_ABSENT_FROM_WORKBOOK_PRESERVE'})
    return {'workbookRows':len(codes),'seededCodedItems':len(items),'workbookPricedOptions':option_count,
            'differences':differences,'missingCodes':sorted(items.keys()-codes),'newCodes':sorted(codes-items.keys()),'automaticCreates':0}

def validate_setup(snapshot):
    if snapshot.get('schemaVersion')!=1 or set(snapshot) != {'schemaVersion','company','users','roles'}: raise ValueError('Complete credential-free setup export required')
    company=snapshot['company']
    if company is None or set(company)!=set(COMPANY)|{'version'} or type(company['version']) is not int or company['version']<0: raise ValueError('Invalid company snapshot')
    roles={identifier(r['id']) for r in snapshot['roles']}
    if len(roles)!=len(snapshot['roles']): raise ValueError('Duplicate role UUID')
    users={};names=set()
    for row in snapshot['users']:
        if set(row)!= {'id','username','displayName','active','roleIds','version'}: raise ValueError('Credential-free complete user fields required')
        uid=identifier(row['id']);name=normalized_username(row['username'])
        if uid in users or name in names: raise ValueError('Duplicate user identity')
        if type(row['active']) is not bool or type(row['version']) is not int or row['version']<0: raise ValueError('Invalid user state/version')
        if len(row['roleIds'])!=len(set(row['roleIds'])) or not set(row['roleIds']) <= roles: raise ValueError('Invalid user role reference')
        users[uid]=row;names.add(name)
    return users,roles

def reconcile_price_examples(examples,current):
    """Tie owner expected totals to a hashed, retained real preview response file.

    This validates supplied evidence, not the server, signature or capture time.
    The operating procedure must establish target/candidate/capture provenance.
    """
    results=[];seen=set()
    for e in examples:
        fields={'jobReference','sourceCode','id','version','expected','previewEvidencePath','previewEvidenceSha256'}
        if set(e)!=fields or not isinstance(e['jobReference'],str) or not e['jobReference'].strip(): raise ValueError('Explicit price example and hashed preview evidence required')
        identifier(e['id']);key=(e['jobReference'],e['id'])
        if key in seen: raise ValueError('Duplicate price example')
        seen.add(key)
        item=next((x for x in current['items'] if x['id']==e['id']),None)
        if item is None or item['sourceCode']!=e['sourceCode'] or type(e['version']) is not int or item['version']!=e['version']: raise ValueError('Stale/mismatched price-example catalog identity')
        if set(e['expected'])!={'netAmount','vatAmount','grossTotal'}: raise ValueError('Complete expected price totals required')
        file=Path(e['previewEvidencePath'])
        if not file.is_absolute() or not file.is_file() or hashlib.sha256(file.read_bytes()).hexdigest()!=e['previewEvidenceSha256']: raise ValueError('Missing/changed price preview evidence')
        preview=json.loads(file.read_text(encoding='utf-8-sig'))
        expected={k:catalog.decimal(v) for k,v in e['expected'].items()}
        observed={k:catalog.decimal(preview[k]) for k in expected}
        if any(v<0 or v.as_tuple().exponent < -2 for v in [*expected.values(),*observed.values()]): raise ValueError('Invalid expected/observed preview money')
        if expected['netAmount']+expected['vatAmount']!=expected['grossTotal'] or observed['netAmount']+observed['vatAmount']!=observed['grossTotal']: raise ValueError('Price totals do not reconcile')
        results.append({'jobReference':e['jobReference'],'id':e['id'],'sourceCode':e['sourceCode'],'version':e['version'],
          'previewEvidencePath':str(file),'previewEvidenceSha256':e['previewEvidenceSha256'],'expected':e['expected'],
          'observed':{k:preview[k] for k in expected},'matches':expected==observed,
          'provenance':'Supplied evidence only; approved-target/candidate/current-capture confirmation still required.'})
    return results

def validate_desired(desired):
    if set(desired)!= {'schemaVersion','company','users','catalogEdits','expectedCounts','priceExamples','approval'} or desired['schemaVersion']!=1: raise ValueError('Unsupported setup input; balances/history/passwords are never accepted')
    if desired['company'] is not None:
        c=desired['company']
        if set(c)!= {'expectedVersion','fields'} or set(c['fields'])!=set(COMPANY) or type(c['expectedVersion']) is not int or c['expectedVersion']<0: raise ValueError('Complete credential-free company fields and expected version required')
        for key,limit in [('legalName',200),('commercialRegistration',30),('vatRegistration',30),('address',500)]:
            value=c['fields'][key]
            if not isinstance(value,str) or not value.strip() or len(value)>limit: raise ValueError('Invalid required company value')
        for key in ['commercialRegistration','vatRegistration']:
            if re.fullmatch(r'[0-9]{1,30}',c['fields'][key]) is None: raise ValueError('Invalid company registration')
        for key in ['phone','email','website']:
            if c['fields'][key] is not None and not isinstance(c['fields'][key],str): raise ValueError('Invalid optional company value')
    if not all(isinstance(desired[x],list) for x in ['users','catalogEdits','priceExamples']): raise ValueError('Explicit roster/edit/example lists required')
    names=set();ids=set()
    for u in desired['users']:
        if set(u)!= {'id','username','displayName','active','roleIds','expectedVersion'}: raise ValueError('Only credential-free explicit staff fields supported')
        name=normalized_username(u['username'])
        if name in names or (u['id'] is not None and u['id'] in ids): raise ValueError('Duplicate roster identity')
        names.add(name)
        if u['id'] is not None: ids.add(identifier(u['id']))
        if type(u['active']) is not bool or not isinstance(u['displayName'],str) or not u['displayName'].strip() or len(u['displayName'])>200 or not isinstance(u['roleIds'],list): raise ValueError('Invalid desired staff')
        if len(u['roleIds'])!=len(set(u['roleIds'])): raise ValueError('Duplicate staff role')
        for role in u['roleIds']: identifier(role)
        if u['expectedVersion'] is not None and (type(u['expectedVersion']) is not int or u['expectedVersion']<0): raise ValueError('Invalid staff version')
    seen=set()
    for edit in desired['catalogEdits']:
        if set(edit)!= {'id','sourceCode','expectedVersion','fields'}: raise ValueError('Only explicit existing catalog edits supported')
        uid=identifier(edit['id'])
        if uid in seen: raise ValueError('Duplicate catalog edit identity')
        seen.add(uid)
        if type(edit['expectedVersion']) is not int or edit['expectedVersion']<0 or not edit['fields'] or not set(edit['fields'])<=set(ITEM): raise ValueError('Invalid existing catalog edit; options/metadata require separately reviewed forward change')
        if 'grossPrice' in edit['fields'] and edit['fields']['grossPrice'] is not None:
            price=edit['fields']['grossPrice']
            if not isinstance(price,str) or re.fullmatch(r'[0-9]+(?:\.[0-9]{1,2})?',price) is None: raise ValueError('Catalog wire price must be a decimal string')
    if desired['expectedCounts'] is not None:
        counts=desired['expectedCounts'];allowed={'categories','items','options','activeItems','selectableItems','inactiveItems','unpricedItems'}
        if set(counts)!=allowed or any(type(v) is not int or v<0 for v in counts.values()): raise ValueError('Exact nonnegative catalog counts required')

def review(workbook,baseline,current=None,setup=None,desired=None):
    result={'schemaVersion':1,'instruction':179,'mode':'READ_ONLY_REVIEW','businessWrites':False,'openingOrHistoryImportSupported':False,
      'launchApproved':False,'applySupported':False,'workbookReconciliation':workbook_reconciliation(workbook,baseline),
      'baselineCounts':catalog.summary(baseline),'currentCounts':None,'currentEditedValues':None,'actions':[],
      'blockers':[],'ownerApproval':'PENDING'}
    blockers=result['blockers'];actions=result['actions']
    if result['workbookReconciliation']['differences']: blockers.append('Workbook/seed differences require explicit decisions; preserve both sources.')
    if workbook.get('formulaCells'): blockers.append('Workbook uses cached formulas; owner must confirm/recalculate the authoritative values before import.')
    if current is None: blockers.append('Approved current target catalog export unavailable.')
    else:
        catalog.validate(current);result['currentCounts']=catalog.summary(current)
        result['currentEditedValues']=catalog.reconcile(baseline,current)['changes']
        old={x['sourceCode']:x['id'] for x in baseline['items'] if x['sourceCode']}
        for row in current['items']:
            if row['sourceCode'] in old and row['id']!=old[row['sourceCode']]: raise ValueError('Current seed code/UUID conflict; never merge/recreate')
    if setup is None: blockers.append('Approved current company/staff/roles export unavailable.')
    else: validate_setup(setup)
    if desired is None:
        blockers.append('Approved company, staff roster, catalog decisions, counts and actual-job price examples unavailable.')
        return result
    validate_desired(desired)
    if desired['approval'] is not None: blockers.append('Approval field is review metadata only; it cannot authorize installation or mutations.')
    if desired['company'] is None or not desired['users']: blockers.append('Actual company details/staff roster incomplete.')
    if not desired['priceExamples']: blockers.append('Actual-job price examples and preview reconciliation missing.')
    elif current is not None:
        result['priceReconciliation']=reconcile_price_examples(desired['priceExamples'],current)
        if any(not x['matches'] for x in result['priceReconciliation']): blockers.append('Actual-job expected/preview prices differ; do not apply configuration.')
    if desired['expectedCounts'] is None: blockers.append('Owner-approved post-setup counts missing.')
    elif current is not None:
        allowed={'categories','items','options','activeItems','selectableItems','inactiveItems','unpricedItems'}
        if set(desired['expectedCounts']) != allowed or any(type(v) is not int or v<0 for v in desired['expectedCounts'].values()): raise ValueError('Exact nonnegative catalog counts required')
        result['countReconciliation']={k:{'expected':v,'observed':result['currentCounts'][k],'matches':v==result['currentCounts'][k]} for k,v in desired['expectedCounts'].items()}
        if any(not x['matches'] for x in result['countReconciliation'].values()): blockers.append('Catalog counts differ from approved expectation; investigate before setup.')
    edits=desired['catalogEdits']; seen=set()
    for edit in edits:
        if set(edit)!= {'id','sourceCode','expectedVersion','fields'}: raise ValueError('Only explicit existing catalog edits supported')
        uid=identifier(edit['id'])
        if uid in seen: raise ValueError('Duplicate catalog edit identity')
        seen.add(uid)
        if not edit['fields'] or not set(edit['fields'])<=set(ITEM): raise ValueError('Unsupported metadata/option edit; separately reviewed forward change required')
        if current is None: continue
        old=next((x for x in current['items'] if x['id']==uid),None)
        if old is None or old['sourceCode']!=edit['sourceCode']: raise ValueError('Missing/mismatched catalog identity; creation forbidden')
        if type(edit['expectedVersion']) is not int or edit['expectedVersion']!=old['version']: raise ValueError('Stale catalog edit; re-export and review')
        proposed=dict(old,**edit['fields']); check=dict(current,items=[proposed if x['id']==uid else x for x in current['items']]);catalog.validate(check)
        if not next(x for x in current['categories'] if x['id']==proposed['categoryId'])['active']: raise ValueError('Catalog update category is inactive; review separately')
        changed=any(catalog.comparable(old,k)!=catalog.comparable(proposed,k) for k in edit['fields'])
        if changed: actions.append({'type':'REVIEW_EXISTING_CATALOG_PUT','id':uid,'sourceCode':old['sourceCode'],'ifMatch':old['version'],'body':{k:proposed[k] for k in ITEM}})
    if setup is not None:
        users,roles=validate_setup(setup)
        if desired['company'] is not None:
            c=desired['company']
            if set(c)!= {'expectedVersion','fields'} or set(c['fields'])!=set(COMPANY): raise ValueError('Complete company fields and expected version required')
            if type(c['expectedVersion']) is not int or c['expectedVersion']!=setup['company']['version']: raise ValueError('Stale company settings')
            if any(c['fields'][k]!=setup['company'][k] for k in COMPANY): actions.append({'type':'REVIEW_COMPANY_PUT','ifMatch':c['expectedVersion'],'body':c['fields']})
        names=set();ids=set()
        for u in desired['users']:
            if set(u)!= {'id','username','displayName','active','roleIds','expectedVersion'}: raise ValueError('Only credential-free explicit staff fields supported')
            name=normalized_username(u['username'])
            if name in names or (u['id'] is not None and u['id'] in ids): raise ValueError('Duplicate roster identity')
            names.add(name);ids.add(u['id'])
            if type(u['active']) is not bool or not u['displayName'] or len(u['roleIds'])!=len(set(u['roleIds'])) or not set(u['roleIds'])<=roles: raise ValueError('Invalid desired staff/roles')
            byname=next((x for x in users.values() if normalized_username(x['username'])==name),None)
            old=users.get(identifier(u['id'])) if u['id'] is not None else byname
            if u['id'] is not None and old is None: raise ValueError('Mapped staff UUID disappeared; do not recreate')
            if old is not None and byname is not None and old['id']!=byname['id']: raise ValueError('Username/UUID conflict')
            if old is None:
                if u['expectedVersion'] is not None or not u['active']: raise ValueError('New staff must use initial active create with no version')
                actions.append({'type':'REVIEW_CREATE_USER_ONCE_REQUERY_BEFORE_RETRY','normalizedUsername':name,'body':{k:u[k] for k in ['username','displayName','roleIds']},'recordReturnedUuid':True})
            else:
                if type(u['expectedVersion']) is not int or u['expectedVersion']!=old['version']: raise ValueError('Stale staff version')
                if any(u[k]!=old[k] for k in ['username','displayName','active']) or set(u['roleIds'])!=set(old['roleIds']):
                    actions.append({'type':'REVIEW_EXISTING_USER_PATCH','id':old['id'],'ifMatch':old['version'],'body':{k:u[k] for k in ['username','displayName','active','roleIds']}})
    blockers.append('Owner review, target classification, backup/recovery and applicable release gates must pass before executing supported administration commands.')
    return result

def price_examples(data):
    catalog.validate(data);examples=[]
    for code in ['AA01','AA37','AA58']:
        row=next((x for x in data['items'] if x['sourceCode']==code),None)
        if row is None or row['grossPrice'] is None: continue
        gross=catalog.decimal(row['grossPrice']);net=(gross/Decimal('1.15')).quantize(Decimal('.01'),rounding=ROUND_HALF_UP)
        examples.append({'sourceCode':code,'id':row['id'],'version':row['version'],'exactUnit':row['unit'],
         'quantity':'1.000','gross':format(gross,'.2f'),'net':format(net,'.2f'),'vat':format(gross-net,'.2f'),
         'scope':'Independent one-unit/base-price arithmetic only; no configured-preview, render or actual-job approval.'})
    return examples

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--workbook',type=Path,required=True);p.add_argument('--baseline',type=Path,required=True)
    p.add_argument('--current-catalog',type=Path);p.add_argument('--current-setup',type=Path);p.add_argument('--desired',type=Path)
    p.add_argument('--source-label');p.add_argument('--output',type=Path,required=True)
    a=p.parse_args();inputs=[x for x in [a.workbook,a.baseline,a.current_catalog,a.current_setup,a.desired] if x]
    if (a.current_catalog or a.current_setup) and not a.source_label: p.error('Current exports require an explicit source label; development/historical is not production approval')
    if a.output.exists() or a.output.resolve() in [x.resolve() for x in inputs]: p.error('Use a new output path; refusing input/evidence overwrite')
    def read(path): return json.loads(path.read_text(encoding='utf-8-sig')) if path else None
    book=workbook_inventory(a.workbook);baseline=read(a.baseline);current=read(a.current_catalog)
    result=review(book,baseline,current,read(a.current_setup),read(a.desired))
    result.update(state='DRAFT_REVIEW_NO_WRITES',sourceLabel=a.source_label,workbookFormulaEvidence={k:v for k,v in book.items() if k!='items'},
       sourcePriceExamples=price_examples(current or baseline),inputs=[{'path':str(x.resolve()),'sha256':hashlib.sha256(x.read_bytes()).hexdigest()} for x in inputs])
    with a.output.open('x',encoding='utf-8') as stream: json.dump(result,stream,ensure_ascii=False,indent=2);stream.write('\n')
    print(json.dumps({'state':result['state'],'blockers':len(result['blockers']),'catalogCreates':0,'businessWrites':False,'output':str(a.output.resolve())}))
if __name__=='__main__': main()
