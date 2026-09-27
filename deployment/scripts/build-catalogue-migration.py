"""Generate the checked-in catalogue seed from Catalogue.xlsx cached cell values.

Run with a Python environment containing openpyxl. The generated migration is
reviewed and committed; production Flyway does not need Python or Excel.
"""
from __future__ import annotations

from decimal import Decimal
from pathlib import Path
from uuid import UUID, uuid5

from openpyxl import load_workbook

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT.parent / "Catalogue.xlsx"
OUTPUT = ROOT / "backend/src/main/resources/db/migration/V22__workbook_catalogue.sql"
NAMESPACE = UUID("bb4e4dd6-9e16-4396-bcf4-4338bde430a1")


def quote(value: object) -> str:
    return "'" + str(value).replace("'", "''") + "'"


def money(value: object) -> str:
    return str(Decimal(str(value)).quantize(Decimal("0.01")))


def option_rule(unit_value: object, item_value: object) -> tuple[str, str] | None:
    if isinstance(unit_value, (int, float, Decimal)):
        return "UNIT_ADD", money(unit_value)
    if isinstance(item_value, (int, float, Decimal)):
        # Workbook size choices state the complete replacement price.
        return "ITEM_ADD", money(item_value)
    if isinstance(unit_value, str) and "50%" in unit_value:
        return "PERCENT", "-50" if "ينزل" in unit_value else "50"
    return None


workbook = load_workbook(SOURCE, data_only=True, read_only=True)
sheet = workbook.active
assert sheet.cell(59, 3).value == "AA58"
lines = [
    "-- Generated from Catalogue.xlsx Sheet1 rows 2-59 by build-catalogue-migration.py.",
    "-- Workbook prices include VAT. Unpriced AA54 size labels are omitted by owner instruction.",
    "ALTER TABLE catalog_item ADD COLUMN source_code VARCHAR(16) UNIQUE;",
    "ALTER TABLE catalog_item ADD COLUMN description_ar TEXT;",
    "ALTER TABLE catalog_item ADD COLUMN material_ar TEXT;",
    "ALTER TABLE catalog_item ADD COLUMN delivery_hours INTEGER;",
    "ALTER TABLE catalog_item ADD COLUMN warranty_ar TEXT;",
    "CREATE TABLE catalog_option (id UUID PRIMARY KEY, catalog_item_id UUID NOT NULL REFERENCES catalog_item(id) ON DELETE CASCADE, position SMALLINT NOT NULL, label_ar VARCHAR(200) NOT NULL, price_rule VARCHAR(16) NOT NULL CHECK (price_rule IN ('UNIT_ADD','ITEM_ADD','UNIT_REPLACE','PERCENT')), price_value NUMERIC(16,2) NOT NULL, group_key VARCHAR(32), UNIQUE(catalog_item_id,position));",
    "GRANT SELECT ON catalog_option TO rowad_runtime;",
    "INSERT INTO catalog_category(id,code,name_ar) VALUES",
]
categories = list(dict.fromkeys(sheet.cell(row, 1).value.strip() for row in range(2, 60)))
for idx, category in enumerate(categories):
    code = f"WORKBOOK_{idx+1:02d}"
    category_id = uuid5(NAMESPACE, f"category:{category}")
    lines.append(f"  ({quote(category_id)},{quote(code)},{quote(category)})" + ("," if idx < len(categories)-1 else ";"))

lines.append("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active,source_code,description_ar,material_ar,delivery_hours,warranty_ar) VALUES")
item_rows = []
option_rows = []
for row in range(2, 60):
    category, name, code, description, material, kind, _, unit, price, hours, warranty = [sheet.cell(row, col).value for col in range(1, 12)]
    category = category.strip()
    item_id = uuid5(NAMESPACE, f"item:{code}")
    category_id = uuid5(NAMESPACE, f"category:{category}")
    item_rows.append("  (" + ",".join((quote(item_id), quote(name.strip()), quote(category_id), quote("SERVICE" if kind == "خدمة" else "PRODUCT"), quote(unit.strip()), money(price), "TRUE", quote(code), quote(description), quote(material), str(hours), quote(warranty))) + ")")
    for position, col in enumerate((12, 15, 18), start=1):
        label, unit_modifier, item_modifier = [sheet.cell(row, col+offset).value for offset in range(3)]
        if not label:
            continue
        rule = option_rule(unit_modifier, item_modifier)
        if rule is None:
            if code != "AA54":
                raise ValueError(f"Unpriced option: row {row}, column {col}")
            continue
        price_rule, value = rule
        if isinstance(item_modifier, (int, float, Decimal)) and str(label).strip().startswith(("مقاس", "كبير")):
            price_rule = "UNIT_REPLACE"
        group_key = quote("SIZE") if price_rule == "UNIT_REPLACE" else "NULL"
        option_id = uuid5(NAMESPACE, f"option:{code}:{position}")
        option_rows.append("  (" + ",".join((quote(option_id),quote(item_id),str(position),quote(str(label).strip()),quote(price_rule),value,group_key)) + ")")
lines.append(",\n".join(item_rows) + ";")
lines.append("INSERT INTO catalog_option(id,catalog_item_id,position,label_ar,price_rule,price_value,group_key) VALUES")
lines.append(",\n".join(option_rows) + ";")
OUTPUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"Wrote {OUTPUT}: {len(item_rows)} items, {len(option_rows)} priced options, {len(categories)} categories")
