"""Independent, order-insensitive row signatures plus byte-by-byte file and balance checks."""
from __future__ import annotations

import hashlib
import re
from collections import defaultdict
from decimal import Decimal

from contract import CHUNK, LAYOUT, MAX_BYTES, amount, code, integrity, local, need, quote, sha, wire


def signature(row):
    values = [{"bytes": len(x), "sha256": sha(x)} if isinstance(x, bytes) else x for x in row]
    return sha(wire(values).encode())


def summary(facts):
    return {name: {"rows": len(items), "sha256": sha("".join(sorted(items)).encode())}
            for name, items in sorted(facts.items())}


def totals(rows):
    amounts = defaultdict(Decimal)
    for account, currency, value in rows:
        amounts[account, code(currency)] += Decimal(amount(value))
    return [{"account": key[0], "currency": key[1], "balance": format(value.normalize(), "f")}
            for key, value in sorted(amounts.items())]


def original_balances(db, remap):
    data = db.execute("""SELECT id,currency,openingBalance FROM finance_accounts
                         UNION ALL SELECT accountId,currency,amount FROM finance_transactions""")
    return totals((remap("account", r[0]), r[1], r[2]) for r in data)


def read_back(db):
    integrity(db)
    tables = [r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*'")]
    facts = {name: [signature(row) for row in db.execute("SELECT * FROM " + quote(name))] for name in tables}
    balances = totals(db.execute("""SELECT id,currency,opening_balance FROM finance_accounts
                                    UNION ALL SELECT account_id,currency,amount FROM finance_transactions"""))
    documents = {}
    for key, size, expected in db.execute("SELECT id,bytes,digest FROM local_documents ORDER BY id"):
        digest = hashlib.sha256()
        n = parts = 0
        for part, block in db.execute("SELECT part,content FROM local_document_parts WHERE document=? ORDER BY part", (key,)):
            need(part == parts and 0 < len(block) == min(CHUNK, size - n), "Invalid restored file part")
            digest.update(block)
            n += len(block)
            parts += 1
        need(n == size and digest.digest() == expected, "Original file differs after restore")
        documents[key] = {"bytes": n, "sha256": digest.hexdigest(), "parts": parts}
    rejects = [
        """SELECT 1 FROM finance_transactions t JOIN finance_accounts a ON t.account_id=a.id
           WHERE t.occurred_at_ms<a.opened_at_ms OR (t.occurrence_day IS NOT NULL AND t.recurrence_id IS NULL)""",
        """SELECT 1 FROM finance_transfers x JOIN finance_transactions s ON s.id=x.source_id
           JOIN finance_transactions t ON t.id=x.target_id WHERE s.account_id=t.account_id OR s.occurred_at_ms<>t.occurred_at_ms""",
        """SELECT 1 FROM finance_transfers x JOIN finance_transfers y ON x.target_id=y.source_id""",
        """SELECT 1 FROM finance_owned_items i JOIN finance_attachments a ON a.id=i.primary_attachment
           WHERE i.transaction_id<>a.transaction_id""",
        """SELECT 1 FROM finance_recurrence_overrides o JOIN finance_transactions t ON t.id=o.transaction_id
           WHERE t.recurrence_id IS NOT o.recurrence_id OR t.occurrence_day IS NOT o.occurrence_day""",
        """SELECT 1 FROM finance_attachments a JOIN local_documents d ON a.document_id=d.id
           WHERE a.kind IN ('PHOTO','PHOTO_ITEM') AND d.mime NOT LIKE 'image/%'""",
        """SELECT 1 FROM bank_mapping m JOIN finance_cards c ON c.id=m.card_id
           WHERE c.account_id IS NOT NULL AND c.account_id<>m.ledger_account""",
    ]
    for query in rejects:
        need(db.execute(query + " LIMIT 1").fetchone() is None, "Inconsistent local relationship")
    for s, t in db.execute("""SELECT s.amount,t.amount FROM finance_transfers x
                             JOIN finance_transactions s ON s.id=x.source_id
                             JOIN finance_transactions t ON t.id=x.target_id"""):
        need(Decimal(s) < 0 < Decimal(t), "Invalid transfer direction")
    return {"tables": summary(facts), "balances": balances, "files": documents}


class Writer:
    """Hash the explicitly mapped values *before* insertion. Compare with two independent reads."""
    def __init__(self, source, target, profile):
        self.src, self.db, self.profile = source, target, profile
        self.facts = {name: [] for (name,) in target.execute(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*'")}
        self.files = {}
        self.changes = defaultdict(int)
        self.excluded = defaultdict(int)
        self.bank_dates = {}
        self.private_issue = None

    def key(self, kind, value):
        if value is None:
            return None
        need(type(value) in (str, int) and str(value).strip(), "Missing financial key")
        return local(self.profile, kind, value)

    def put(self, table, *values):
        self.facts[table].append(signature(values))
        self.db.execute("INSERT INTO " + quote(table) + " VALUES (" + ",".join("?" for _ in values) + ")", values)

    def document(self, key, title, mime, size, digest, chunks):
        need(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9+._-]{0,126}/[a-zA-Z0-9][a-zA-Z0-9+._-]{0,126}", mime)
             and 0 < size <= MAX_BYTES and re.fullmatch("[0-9a-f]{64}", digest), "Invalid original metadata")
        self.put("local_documents", key, title, mime, size, bytes.fromhex(digest))
        output = hashlib.sha256()
        count = part = 0
        pending = bytearray()

        def flush():
            nonlocal part
            self.put("local_document_parts", key, part, bytes(pending))
            part += 1
            pending.clear()

        for block in chunks:
            need(isinstance(block, bytes) and 0 < len(block) <= CHUNK and count+len(block) <= size, "Invalid source file block")
            count += len(block)
            output.update(block)
            available = CHUNK - len(pending)
            pending.extend(block[:available])
            if len(pending) == CHUNK:
                flush()
            pending.extend(block[available:])
        if pending:
            flush()
        need(count == size and output.hexdigest() == digest, "Missing or changed original file")
        self.files[key] = {"bytes": count, "sha256": digest, "parts": part}

    def binary(self, key, title, mime, raw):
        self.document(key, title, mime, len(raw), sha(raw), (raw[i:i+CHUNK] for i in range(0, len(raw), CHUNK)))

    def report(self):
        tables = summary(self.facts)
        counts = {}
        for table in sorted(LAYOUT["tables"]):
            n = self.src.execute("SELECT count(*) FROM " + quote(table)).fetchone()[0]
            counts[table] = n
            need(tables[table]["rows"] == n + self.changes.get("added." + table, 0), "Unexplained row count difference")
        projected = {"tables": tables, "balances": original_balances(self.src, self.key), "files": self.files}
        return {"sourceCounts": counts, "sourceProjection": projected, "latestBankReadingMs": self.bank_dates,
                "transformations": dict(self.changes), "exclusions": dict(self.excluded), "unresolved": []}
