"""Synthetic fixtures only. No path into a Gradle source set or the production CLI."""
import os
import shutil
import sqlite3
import struct
import subprocess
import sys
import time
import zipfile
import zlib
from datetime import datetime, timedelta, timezone
from functools import lru_cache
from pathlib import Path

from contract import AUXILIARY, CHUNK, LAYOUT, digest_file, local, need, quote, sha, wire

SECOND = local("second")
TEST_MS = 1792891800000
FILE_TABLE = "sample_backup_finance_files"
CHUNK_TABLE = "sample_backup_finance_chunks"


@lru_cache
def image(item):
    """Make a real lossless, multi-part image with no external assets."""
    width, height = 300, 240

    def segment(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    data = bytearray()
    for y in range(height):
        data.append(0)
        for x in range(width):
            color = (220 - y // 6, 236 - y // 9, 222 - y // 12)
            if item:
                if ((x-146)/64)**2 + ((y-136)/62)**2 < 1:
                    color = (239, 124+x//6, 41)
                if ((x-171)/30)**2 + ((y-70+(x-171)*.42)/11)**2 < 1:
                    color = (29, 101, 58)
            elif 84 <= x < 216 and 23 <= y < 214:
                color = (253, 252, 248)
                if (y in range(41,57) and 112<x<187) or (74<=y<164 and y % 15 < 3 and (98<x<149 or 166<x<204)):
                    color = (50, 79, 63)
                if 176 <= y <= 198 and 109 < x < 191 and (x*x % 17) < 9:
                    color = (25, 30, 30)
            data.extend(color)
    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + segment(b"IHDR", header) + segment(b"IDAT", zlib.compress(bytes(data), 0)) + segment(b"IEND", b"")


def profile(path, at, inactive=False, update=False, modify=None, wal=False):
    db = sqlite3.connect(path)
    if wal:
        db.execute("PRAGMA journal_mode=WAL")
        db.execute("PRAGMA wal_autocheckpoint=0")
    db.execute("PRAGMA user_version=30")
    db.execute("CREATE TABLE room_master_table(id INTEGER,identity_hash TEXT)")
    db.execute("INSERT INTO room_master_table VALUES (42,?)", (LAYOUT["identity"],))
    for table, columns in LAYOUT["tables"].items():
        fields = ",".join(quote(name) + " " + affinity for name, affinity in columns.items())
        db.execute(f"CREATE TABLE {quote(table)}({fields})")
    for table, fields in AUXILIARY.items():
        db.execute(f"CREATE TABLE {quote(table)}(" + ",".join(quote(name) for name in fields.split()) + ")")
    db.execute(f"CREATE TABLE {FILE_TABLE}(id TEXT,source TEXT,size INTEGER,sha256 TEXT)")
    db.execute(f"CREATE TABLE {CHUNK_TABLE}(id TEXT,part INTEGER,bytes BLOB)")
    db.commit()

    def add(table, *values):
        db.execute(f"INSERT INTO {quote(table)} VALUES (" + ",".join("?" for _ in values) + ")", values)

    def pref(name, payload):
        add("hub_preferences", name, wire(payload))

    tx = lambda i: local("old-row", i)
    today = datetime.fromtimestamp(at // 1000, timezone.utc).date()
    date = str(today)
    iso = lambda x: datetime.fromtimestamp(x // 1000, timezone.utc).isoformat()
    add("finance_accounts", "wallet", "Everyday", "EUR", "1785.30", 0, 1)
    if inactive:
        add("finance_titles", 1, "Workshop", "work")
        add("finance_transactions", 1, "wallet", tx(1), 1, "9.90" if not update else "19.91", "EUR",
            None, None, 0, "", at, at, at, None, None, None, None, None, None)
        db.commit()
        return db
    add("finance_accounts", "save", "Savings", "EUR", "700.00", 0, 1)
    add("finance_accounts", "travel", "Travel wallet", "DKK", "62.35", 0, 1)
    add("finance_cards", "card", "Debit", "Visa", "North Bank", "wallet", "4826", "11/30", "ACTIVE", None)
    add("finance_chains", 1, "Green Basket", "chain")
    add("finance_products", 1, "Oranges", "fruit")
    add("finance_titles", 1, "Groceries", "title")
    add("finance_tags", 1, "Weekly", "tag")
    add("finance_stores", "store", 1)
    add("places", "store", "Market Square")
    add("finance_macros", "group", "Household", "wallet", "EUR", at, "Shopping", at)
    add("finance_recurrences", "rent", "Rent", "-890", "EUR", "wallet", None, "", None, "",
        1, 0, str(today.replace(day=1)), None, 2, 1, at, at, "EXPENSE", None, None, None, None, None, None)
    later = str((today.replace(day=1) + timedelta(days=32)).replace(day=1))
    add("finance_recurrences", "pay", "Salary", "2600", "EUR", "wallet", None, "", None, "",
        None, 1, str(today.replace(day=1)), None, 1, 1, at, at, "INCOME", None, None, None, None, None, None)
    add("finance_recurrences", "exchange", "Travel fund", "-100", "EUR", "wallet", None, "", None, "",
        12, 0, str(today.replace(day=1)), None, None, 1, at, at, "TRANSFER", "travel", "741.22", "7.46", "0.61", "EUR", None)
    add("finance_recurrence_tags", "rent", 1)
    add("finance_recurrence_overrides", "rent", later, "-900.05", None, 0, None, at)
    add("finance_recurrence_overrides", "exchange", str(today.replace(day=12)), None, None, 1, None, at)
    add("contacts", 1, "linked")
    add("contact_fields", 1, 1, "name", "Studio North", 1, 1)
    add("contact_fields", 2, 1, "email", "DO_NOT_COPY_THIS_FIELD", 1, 1)
    add("contacts", 2, "foreign")
    add("contact_fields", 3, 2, "name", "DO_NOT_COPY_THIS_FIELD", 1, 1)
    add("hub_contexts", 1, "finance_transaction_context")
    add("hub_entity_bindings", 100, "people", "person", "linked", "ACTIVE")
    add("hub_context_members", 1, 100)
    add("hub_context_members", 1, 3)
    add("hub_tags", 100, "Essentials", "soldi")
    add("hub_tags", 101, "Home", "soldi.category")
    add("hub_entity_bindings", 101, "soldi", "recurrence", "rent", "ACTIVE")
    add("hub_tag_assignments", 101, 101)
    add("hub_tag_assignments", 1, 100)
    add("finance_transaction_tags", 1, 1)
    names = [
        ("Groceries", "-42.80", "Food & drink"), ("Morning coffee", "-3.60", "Dining"),
        ("Salary", "2600.00", "Work"), ("Metro pass", "-37.00", "Transport"),
        ("Bookshop", "-18.40", "Shopping"), ("Rent", "-890.00", "Housing"),
        ("Currency exchange", "-100.00", "Transfers"), ("Currency exchange", "741.22", "Transfers"),
        ("Music plan", "-9.99", "Subscriptions"), ("Cashback", "12.35", "Rewards"),
    ]
    if update:
        names.append(("New payment", "-0.27", "Dining"))
    for number, (title, value, category) in enumerate(names, 1):
        instant = at - (7 if number == 8 else number) * 1000
        if number != 1:
            add("finance_titles", number, title + (" received" if number == 8 else ""), "title" + str(number))
        add("hub_tags", number, category, "soldi.category")
        add("hub_entity_bindings", number, "soldi", "transaction", tx(number), "ACTIVE")
        add("hub_tag_assignments", number, number)
        add("finance_transactions", number, "travel" if number==8 else "wallet", tx(number), number, value,
            "DKK" if number==8 else "EUR", 1 if number==1 else None, "store" if number==1 else None,
            int(number==1), "Loyalty discount" if number==1 else "", instant, instant, instant, None,
            "group" if number==1 else None, "rent" if number==6 else None, str(today.replace(day=1)) if number==6 else None,
            at+86400000 if number==5 else None, None)
    add("finance_recurrence_overrides", "rent", str(today.replace(day=1)), None, None, 0, 6, at)
    add("finance_transfers", "exchange-1", 7, 8, "7.46", "0.61", "EUR", at)
    add("finance_line_items", 1, 1, "Oranges", "2.50", "2.11", 1, "fruit")
    add("finance_line_items", 2, 1, "Pantry", "1", "38.10", None, "pantry")
    for n, kind in enumerate(("PHOTO_URI", "PHOTO_ITEM:fruit")):
        data, key = image(n), "attachment-" + str(n)
        uri = "content://example.invalid/" + key
        add("finance_attachments", key, 1, kind, uri, "Oranges" if n else "Receipt", "image/png", at)
        add(FILE_TABLE, key, uri, len(data), sha(data))
        for i in range(0, len(data), CHUNK):
            add(CHUNK_TABLE, key, i//CHUNK, data[i:i+CHUNK])
        add("finance_photo_index", key, 1, uri, sha(data), "local", "1", bytes([0,2,43,9]), "", "Food", "READY", None, at, at)
    add("finance_owned_items", "item", 1, "Market basket", "attachment-1", at, at, None, None)
    pref("soldi_view_v2", {"group_by_day": False, "hide_future": False, "ignore_transfers": False,
                           "daily_balance": False, "show_account_currency": True})
    pref("soldi_receipt_product_aliases", {"alias:orange": "Oranges"})
    pref("soldi_receipt_import", {"chatgpt_enrichment_enabled": True})
    pref("elsewhere", {"text": "DO_NOT_COPY_THIS_FIELD"})
    accounts = [("north", "North Bank", "EUR"), ("south", "City Bank", "DKK")]
    snapshot = {
        "accounts": [{"id": a, "bank": b, "currencies": [c], "balance_types": ["ITBD"]} for a,b,c in accounts],
        "balances": [{"account_id": a, "bank": b, "type": "ITBD", "currency": c,
                      "amount": "3274.61" if a == "north" else "803.57", "reference_date": date,
                      "last_changed_at": iso(at-15000)} for a,b,c in accounts],
        "transactions": [{"id": i, "account_id": "north", "bank": "North Bank", "description": desc, "currency": "EUR",
                          "status": status, "amount": value, "direction": "DBIT", "date": date}
                         for i,desc,value,status in [("one","Green Basket","-42.80","BOOK"),("two","Metro pass","-37","BOOK"),
                                                     ("three","Bistro","-11.05","PDNG"),("four","Stationery","-5.01","BOOK")]],
        "cache": {"fetched_at": iso(at-1000), "complete": True, "stale": False}, "partial_accounts": []}
    pref("soldi.banking.v1", {"cache": wire(snapshot), "credential": "DO_NOT_COPY_THIS_FIELD",
         "reconciliation": wire({"account_links":{"north":"wallet","south":"travel"},
                                 "matched_transactions":{"north:one":tx(1)}})})
    for n in (1, 2):
        payload = {"transactions": [{"description":"Green Basket", "booking_date":date,
                    "creditor_account_additional_identification":[{"issuer":"Card", "identification":"••••4826"}]}]}
        if n == 2:
            payload["session_token"] = "DO_NOT_COPY_THIS_FIELD"
        body = wire(payload)
        pref("soldi.banking.raw.v1." + sha(body.encode()), {"bank":"North Bank", "account_id":"north",
            "transaction_ids":["one"], "observed_at":iso(at-86400000*n), "kind":"transactions_page",
            "payload_json":body, "sha256":sha(body.encode())})
    pref("soldi.gmail.v1", {"catalog":wire({"receipts":[{"id":"mail","subject":"Grocery receipt",
        "sender":"DO_NOT_COPY_THIS_FIELD","date":date,"received":iso(at),"merchant":"Green Basket",
        "currency":"EUR","amount":"42.80"}],"links":{"mail":"north:one"},"excluded":[]})})
    sub = {"doc":{"title":"Music plan","docid":"demo-plan"}, "state":"ACTIVE",
           "pricing":{"price":"EUR 9.99","period":"P1M"}, "renewalDate":iso(at+86400000*5)}
    pref("soldi.play_subscriptions.v1", {"catalog":wire({"subscriptions":[sub],"links":{"north:two":sha(b"demo-plan")}})})
    if modify:
        modify(db)
    db.commit()
    return db


def fixture(directory, *, at=TEST_MS, update=False, modify=None, wal=False):
    base = directory / "inputs"
    base.mkdir(parents=True)
    (base / "profiles").mkdir()
    catalog = []
    for key in ("personal", SECOND):
        temp = directory / (key + ".db")
        db = profile(temp, at, inactive=key != "personal", update=update, modify=modify, wal=wal)
        try:
            shutil.copyfile(temp, base / "profiles" / temp.name)
            if wal:
                shutil.copyfile(str(temp) + "-wal", base / "profiles" / (key + ".db-wal"))
        finally:
            db.close()
        catalog.append({"id": key, "name": "Everyday" if key == "personal" else "Studio",
                        "generation": 8 if not update else 9})
    manifest = {"format":"sample-database-bundle", "version":1, "activeProfileId":"personal", "createdAtMs":at,
                "profiles":catalog, "attachments":[], "archives":[],
                "members":[{"path":"profiles/" + f.name,"bytes":f.stat().st_size,"sha256":digest_file(f)}
                           for f in sorted((base / "profiles").iterdir())]}
    if wal:
        manifest["wal"] = {p["id"]: True for p in catalog}
    (base / "manifest.json").write_text(wire(manifest))
    if wal:
        return base
    target = directory / "synthetic.zip"
    with zipfile.ZipFile(target, "x", zipfile.ZIP_DEFLATED) as out:
        for path in sorted(base.rglob("*")):
            if path.is_file():
                out.write(path, path.relative_to(base).as_posix())
    return target


def new_key(directory):
    key = directory / "hybrid.key"
    subprocess.run(["age-keygen", "-pq", "-o", str(key)], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    key.chmod(0o600)
    return key


def for_emulator(path):
    from convert import convert
    need(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == "gernalix/Soldi")
    os.umask(0o077)
    path.mkdir(parents=True)
    (path / "originals").write_text("".join(sha(image(index))+"\n" for index in range(2)))
    key = new_key(path)
    minute = time.time_ns() // 1000000
    source = fixture(path / "frozen", at=minute)
    preview = convert(source, path / "preview", key, synthetic=True, dry_run=True)
    report = convert(source, path / "ready", key, synthetic=True,
                     verified_dry_run=path / "preview/parity.json")
    need(report["matchedDryRun"] and report["profiles"] == preview["profiles"], "Simulation mismatch")
    (path / "projection.json").write_text(wire({profile: data["sourceProjection"]["tables"]
                                                for profile, data in report["profiles"].items()}))
    with (path / "hybrid.pub").open("xb") as out:
        subprocess.run(["age-keygen", "-y", str(key)], check=True, stdout=out, stderr=subprocess.DEVNULL)


if __name__ == "__main__":
    for_emulator(Path(sys.argv[1]))
