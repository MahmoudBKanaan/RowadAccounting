"""Meaningful export/reconciliation guards, using the actual migrated inventory as a fixture."""
from pathlib import Path
from copy import deepcopy
import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
import uuid

baseline_path = Path(sys.argv.pop(1))
repo = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('commercial', repo / 'deployment/scripts/reconcile-commercial-catalog.py')
commercial = importlib.util.module_from_spec(spec)
spec.loader.exec_module(commercial)
baseline = json.loads(baseline_path.read_text(encoding='utf-8-sig'))

class ReconciliationGuards(unittest.TestCase):
    def test_actual_fresh_inventory_and_pending_approval(self):
        value = commercial.reconcile(baseline)
        self.assertEqual(value['baselineSummary']['items'], 88)
        self.assertEqual(value['baselineSummary']['selectableItems'], 58)
        self.assertEqual(value['baselineSummary']['inactiveItems'], 30)
        self.assertEqual(value['currentDatabase'], 'NOT RUN')
        self.assertIsNone(value['changes'])
        self.assertEqual(value['commercialApproval'], 'PENDING')
        self.assertFalse(value['launchApproved'])

    def test_decimal_scale_alone_is_not_a_commercial_change(self):
        current = deepcopy(baseline)
        item = next(i for i in current['items'] if i['grossPrice'])
        item['grossPrice'] = str(int(commercial.decimal(item['grossPrice'])))
        self.assertEqual(commercial.reconcile(baseline, current)['changes'], [])

    def test_similar_names_do_not_merge_different_ids(self):
        current = deepcopy(baseline)
        original = current['items'].pop(0)
        added = deepcopy(original)
        added.update(id=str(uuid.uuid4()), sourceCode=None)
        current['items'].append(added)
        current['options'] = [o for o in current['options'] if o['catalogItemId'] != original['id']]
        changes = commercial.reconcile(baseline, current)['changes']
        self.assertTrue(any(c['id'] == original['id'] and c['action'] == 'REMOVED' for c in changes))
        self.assertTrue(any(c['id'] == added['id'] and c['action'] == 'ADDED' for c in changes))

    def test_unit_price_active_category_and_option_edits_are_explicit(self):
        current = deepcopy(baseline)
        item = next(i for i in current['items'] if i['sourceCode'] == 'AA01')
        item.update(unit='متر مربع', grossPrice='81.00', active=False)
        next(c for c in current['categories'] if c['id'] == item['categoryId'])['active'] = False
        current['options'][0]['priceValue'] = '123.45'
        changes = commercial.reconcile(baseline, current)['changes']
        edited = next(c for c in changes if c['id'] == item['id'])
        self.assertEqual(set(edited['fields']), {'unit', 'grossPrice', 'active'})
        self.assertTrue(any(c['section'] == 'categories' and 'active' in c['fields'] for c in changes))
        self.assertTrue(any(c['section'] == 'options' and 'priceValue' in c['fields'] for c in changes))

    def test_inactive_category_changes_effective_selectability(self):
        current = deepcopy(baseline)
        category = next(c for c in current['categories'] if any(i['categoryId'] == c['id'] and i['active'] for i in current['items']))
        category['active'] = False
        self.assertLess(commercial.summary(current)['selectableItems'], 58)

    def test_version_only_change_is_not_hidden(self):
        current = deepcopy(baseline)
        current['items'][0]['version'] += 1
        self.assertEqual(commercial.reconcile(baseline, current)['changes'][0]['action'], 'VERSION_ONLY')

    def test_duplicate_ids_and_stable_codes_rejected(self):
        for section, field in [('items', 'id'), ('categories', 'code'), ('items', 'sourceCode')]:
            current = deepcopy(baseline)
            rows = [r for r in current[section] if r[field] is not None]
            rows[1][field] = rows[0][field]
            with self.subTest(section=section, field=field), self.assertRaises(ValueError):
                commercial.validate(current)

    def test_orphan_item_and_option_rejected(self):
        for section, field in [('items', 'categoryId'), ('options', 'catalogItemId')]:
            current = deepcopy(baseline)
            current[section][0][field] = str(uuid.uuid4())
            with self.subTest(section=section), self.assertRaises(ValueError):
                commercial.validate(current)

    def test_missing_sections_and_duplicate_option_positions_rejected(self):
        current = deepcopy(baseline)
        del current['options']
        with self.assertRaises(ValueError):
            commercial.validate(current)
        current = deepcopy(baseline)
        duplicate = deepcopy(current['options'][0])
        duplicate['id'] = str(uuid.uuid4())
        current['options'].append(duplicate)
        with self.assertRaises(ValueError):
            commercial.validate(current)

    def test_invalid_active_price_money_and_non_finite_rules_rejected(self):
        for value in [None, '0.00', '-1.00', 'NaN', 'Infinity', '1.001', '1000000.01', 10]:
            current = deepcopy(baseline)
            item = next(i for i in current['items'] if i['active'])
            item['grossPrice'] = value
            with self.subTest(value=value), self.assertRaises(ValueError):
                commercial.validate(current)
        current = deepcopy(baseline)
        current['options'][0]['priceValue'] = 'NaN'
        with self.assertRaises(ValueError):
            commercial.validate(current)

    def test_invalid_boolean_and_version_rejected(self):
        for field, value in [('active', 'true'), ('version', True), ('version', -1)]:
            current = deepcopy(baseline)
            current['items'][0][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                commercial.validate(current)

    def test_cli_requires_source_label_and_refuses_overwriting_input(self):
        with tempfile.TemporaryDirectory(prefix='rowad-catalog-guard-') as directory:
            output = Path(directory) / 'review.json'
            script = repo / 'deployment/scripts/reconcile-commercial-catalog.py'
            commands = [
                [str(script), '--baseline', str(baseline_path), '--current', str(baseline_path), '--output', str(output)],
                [str(script), '--baseline', str(baseline_path), '--output', str(baseline_path)],
            ]
            for arguments in commands:
                child = subprocess.run([sys.executable, *arguments], capture_output=True, text=True)
                self.assertEqual(child.returncode, 2)
                self.assertFalse(output.exists())

if __name__ == '__main__':
    unittest.main(verbosity=2)
