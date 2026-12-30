"""Shared file contracts and strict conversions. Standard library only, Python 3.11+."""
from __future__ import annotations

import hashlib
import json
import re
import sqlite3
import uuid
from datetime import date, datetime, timezone
from decimal import Decimal, getcontext
from pathlib import Path

getcontext().prec = 100
HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
COMMON = ROOT / "shared/android-common"
SCHEMA = COMMON / "storage/src/main/resources/common"
APP = ROOT / "apps/soldi/src/main/resources/soldi"
FORMAT = dict(line.split("=", 1) for line in
              (COMMON / "backup/src/main/resources/common/bundle.properties").read_text().splitlines() if "=" in line)
LAYOUT = json.loads((HERE / "layout.json").read_text())
CHUNK = int(FORMAT["chunkBytes"])
MAX_BYTES = int(FORMAT["maxBytes"])
PRODUCT = "com.gernalix.soldi"
NAMESPACE = uuid.UUID("055d4bd9-44f4-4a0d-819e-e5e3a9ba2679")
AUXILIARY = {
    "hub_preferences": "namespace json",
    "hub_entity_bindings": "id module_id entity_kind canonical_id lifecycle",
    "hub_tag_assignments": "target_binding_id tag_id",
    "hub_tags": "id name namespace",
    "hub_contexts": "id context_type_id",
    "hub_context_members": "context_id entity_id",
    "places": "uuid nickname",
    "contacts": "id public_id",
    "contact_fields": "id contact_id field_type value is_primary position",
}


class Blocked(Exception):
    """Only fixed messages, profile index and local remapped IDs belong in errors."""


def need(test, message="Unresolved data or relationship"):
    if not test:
        raise Blocked(message)


def string(value, maximum=1 << 20, blank=False):
    need(type(value) is str and "\0" not in value and len(value) <= maximum and (blank or value.strip()),
         "Invalid text or empty key")
    return value


def millis(value, optional=False):
    if optional and value is None:
        return None
    need(type(value) is int and -(2**63) <= value < 2**63, "Expected integer milliseconds")
    return value


def count(value):
    need(millis(value) >= 0, "Negative revision or count")
    return value


def iso_ms(value):
    if value is None:
        return None
    text = string(value, 80)
    need(re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?(?:Z|[+-]\d\d:\d\d)", text),
         "A timestamp needs a time zone")
    point = datetime.fromisoformat(text)
    delta = point.astimezone(timezone.utc) - datetime(1970, 1, 1, tzinfo=timezone.utc)
    return millis(delta.days * 86400000 + delta.seconds * 1000 + delta.microseconds // 1000)


def civil(value):
    if value is None:
        return None
    need(date.fromisoformat(value).isoformat() == value, "Invalid civil date")
    return value


def code(value):
    need(re.fullmatch("[A-Z]{3}", string(value, 3)), "Unknown currency")
    return value


def flag(value):
    need(type(value) in (bool, int) and value in (0, 1), "Invalid flag")
    return int(value)


def amount(value, optional=False):
    if optional and value is None:
        return None
    need(type(value) in (int, str, Decimal) and re.fullmatch(r"-?\d{1,40}(?:\.\d{1,12})?", str(value)),
         "Invalid or unsupported exact amount")
    number = Decimal(value)
    need(len(number.as_tuple().digits) <= 40, "Decimal exceeds product precision")
    return format(number, "f")


def wire(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def parse(text):
    def pairs(items):
        data = dict(items)
        need(len(data) == len(items), "Duplicate JSON field")
        return data

    def reject(_):
        raise Blocked("Unsupported JSON number")
    return json.loads(text, object_pairs_hook=pairs, parse_float=Decimal, parse_constant=reject)


def obj(value):
    if isinstance(value, str):
        value = parse(value)
    need(type(value) is dict, "Expected a JSON object")
    return value


def array(value):
    need(type(value) is list, "Expected a JSON array")
    return value


def sha(data):
    return hashlib.sha256(data).hexdigest()


def digest_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def local(*values):
    return str(uuid.uuid5(NAMESPACE, wire(values)))


def quote(name):
    need(re.fullmatch(r"[a-zA-Z0-9_]+", name), "Unknown SQL identifier")
    return '"' + name + '"'


def read_only(path):
    # In a private staging directory, SQLite may reconstruct a transient SHM index.
    # Do not use immutable=1. It would ignore committed frames still in a WAL.
    db = sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
    db.row_factory = sqlite3.Row
    db.enable_load_extension(False)
    db.executescript("PRAGMA query_only=ON; PRAGMA trusted_schema=OFF; PRAGMA foreign_keys=ON; PRAGMA temp_store=MEMORY;")
    return db


def integrity(db):
    need([row[0] for row in db.execute("PRAGMA integrity_check")] == ["ok"], "SQLite integrity error")
    need(db.execute("PRAGMA foreign_key_check").fetchone() is None, "Broken foreign key")


def schema(db):
    db.execute("PRAGMA journal_mode=DELETE")
    db.executescript("PRAGMA foreign_keys=ON; PRAGMA secure_delete=ON; PRAGMA temp_store=MEMORY; BEGIN IMMEDIATE;")
    for path in (SCHEMA / "profile.sql", APP / "banking.sql", APP / "ledger.sql"):
        for statement in re.split(r";[ \t]*(?:\r?\n|$)", path.read_text().strip()):
            if statement.strip():
                db.execute(statement.strip())
    guard = (SCHEMA / "guard.sql").read_text().strip()
    for (table,) in list(db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*'")):
        fields = [quote(row[1]) for row in db.execute("PRAGMA table_info(" + quote(table) + ")") if row[1].endswith("_ms")]
        if not fields:
            continue
        invalid = " OR ".join(f"(NEW.{f} IS NOT NULL AND typeof(NEW.{f}) <> 'integer')" for f in fields)
        for event in ("INSERT", "UPDATE"):
            db.execute(guard.format(name=quote(f"epoch_{event}_{table}"), event=event, table=quote(table), invalid=invalid))
    db.execute("PRAGMA user_version=1")
