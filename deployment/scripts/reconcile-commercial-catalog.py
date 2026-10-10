"""Compare a full migrated catalog with an explicitly supplied read-only current export.

Produces review evidence only. Never connects to a database, updates values, or approves them.
"""
from pathlib import Path
from decimal import Decimal, InvalidOperation
import argparse
import hashlib
import json
import uuid

BUSINESS_FIELDS = {
    'categories': ['code', 'nameAr', 'active'],
    'items': ['sourceCode', 'nameAr', 'categoryId', 'kind', 'unit', 'grossPrice', 'active', 'descriptionAr', 'materialAr', 'deliveryHours', 'warrantyAr'],
    'options': ['catalogItemId', 'position', 'labelAr', 'priceRule', 'priceValue', 'groupKey'],
}

def validate(data):
    if data.get('schemaVersion') != 1:
        raise ValueError('Unsupported catalog export version')
    indexed = {}
    for section, fields in BUSINESS_FIELDS.items():
        rows = data.get(section)
        if not isinstance(rows, list):
            raise ValueError('Missing full inventory: ' + section)
        indexed[section] = {}
        for row in rows:
            uuid.UUID(row['id'])
            if row['id'] in indexed[section] or any(field not in row for field in fields):
                raise ValueError('Duplicate ID or missing field in ' + section)
            indexed[section][row['id']] = row
    for section, field in [('categories', 'code'), ('items', 'sourceCode')]:
        values = [r[field] for r in data[section] if r[field] is not None]
        if len(set(values)) != len(values):
            raise ValueError('Duplicate stable code')
    for row in data['categories'] + data['items']:
        if type(row['active']) is not bool or type(row.get('version')) is not int or row['version'] < 0:
            raise ValueError('Invalid state/version')
    for item in data['items']:
        if item['categoryId'] not in indexed['categories'] or item['kind'] not in ('PRODUCT', 'SERVICE'):
            raise ValueError('Invalid catalog reference/kind')
        if not isinstance(item['unit'], str) or not item['unit'].strip():
            raise ValueError('Missing exact unit')
        value = item['grossPrice']
        if value is None:
            if item['active']:
                raise ValueError('Active item has no price')
        else:
            number = decimal(value)
            if not 0 < number <= Decimal('1000000') or number.as_tuple().exponent < -2:
                raise ValueError('Invalid gross price')
    positions = set()
    for option in data['options']:
        if option['catalogItemId'] not in indexed['items'] or option['priceRule'] not in ('UNIT_ADD', 'ITEM_ADD', 'UNIT_REPLACE', 'PERCENT'):
            raise ValueError('Invalid option reference/rule')
        decimal(option['priceValue'])
        key = (option['catalogItemId'], option['position'])
        if type(option['position']) is not int or key in positions:
            raise ValueError('Invalid/duplicate option position')
        positions.add(key)
    return indexed

def decimal(value):
    if not isinstance(value, str):
        raise ValueError('Money/rules require decimal strings')
    try:
        number = Decimal(value)
    except InvalidOperation as error:
        raise ValueError('Invalid decimal') from error
    if not number.is_finite():
        raise ValueError('Non-finite decimal')
    return number

def comparable(row, field):
    value = row[field]
    return decimal(value) if value is not None and field in ('grossPrice', 'priceValue') else value

def summary(data):
    validate(data)
    categories = {r['id']: r for r in data['categories']}
    return dict(categories=len(categories), items=len(data['items']), options=len(data['options']),
                activeItems=sum(r['active'] for r in data['items']),
                selectableItems=sum(r['active'] and r['grossPrice'] is not None and decimal(r['grossPrice']) > 0 and categories[r['categoryId']]['active'] for r in data['items']),
                inactiveItems=sum(not r['active'] for r in data['items']),
                unpricedItems=sum(r['grossPrice'] is None for r in data['items']),
                units={u: sum(r['unit'] == u for r in data['items']) for u in sorted({r['unit'] for r in data['items']})},
                optionRules={rule: sum(r['priceRule'] == rule for r in data['options']) for rule in sorted({r['priceRule'] for r in data['options']})})

def reconcile(baseline, current=None):
    left = validate(baseline)
    result = dict(schemaVersion=1, instruction=49, baselineSummary=summary(baseline),
                  currentDatabase='NOT RUN', commercialApproval='PENDING', approver=None, launchApproved=False,
                  matchingUsesStableIds=True, changes=None)
    if current is None:
        return result
    right = validate(current)
    changes = []
    for section, fields in BUSINESS_FIELDS.items():
        for identifier in sorted(left[section].keys() | right[section].keys()):
            old, new = left[section].get(identifier), right[section].get(identifier)
            if old is None or new is None:
                changes.append(dict(section=section, id=identifier, action='ADDED' if old is None else 'REMOVED', before=old, after=new))
                continue
            changed = {f: dict(before=old[f], after=new[f]) for f in fields if comparable(old, f) != comparable(new, f)}
            if changed:
                changes.append(dict(section=section, id=identifier, action='CHANGED', fields=changed))
            elif old.get('version') != new.get('version'):
                changes.append(dict(section=section, id=identifier, action='VERSION_ONLY', beforeVersion=old.get('version'), afterVersion=new.get('version')))
    result.update(currentDatabase='EXPLICIT_EXPORT_COMPARED_SOURCE_REQUIRES_CONFIRMATION', currentSummary=summary(current), changes=changes)
    return result

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline', type=Path, required=True)
    parser.add_argument('--current', type=Path)
    parser.add_argument('--source-label')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.current and not args.source_label:
        parser.error('--current requires an explicit --source-label; an export alone is not production approval')
    if args.output.resolve() in [p.resolve() for p in (args.baseline, args.current) if p]:
        parser.error('Output cannot overwrite an input')
    def read(path):
        return json.loads(path.read_text(encoding='utf-8-sig'))
    result = reconcile(read(args.baseline), read(args.current) if args.current else None)
    result['inputs'] = [dict(path=str(p.resolve()), sha256=hashlib.sha256(p.read_bytes()).hexdigest()) for p in (args.baseline, args.current) if p]
    result['currentSourceLabel'] = args.source_label if args.current else None
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(dict(instruction=49, baselineSummary=result['baselineSummary'], currentDatabase=result['currentDatabase'], commercialApproval='PENDING', launchApproved=False)))

if __name__ == '__main__':
    main()
