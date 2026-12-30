"""Projection of financial rows. Shared identifiers never become local keys."""
from __future__ import annotations

import re
from collections import Counter, defaultdict
from decimal import Decimal
from itertools import chain

from contract import (LAYOUT, amount, civil, code, count, flag, millis, need, quote, string)


def records(db, name):
    columns = ",".join(quote(col) for col in LAYOUT["tables"][name])
    for row in db.execute(f"SELECT {columns} FROM {quote(name)} ORDER BY rowid"):
        yield row


def unique(values, message):
    choices = {value for value in values if value is not None}
    need(len(choices) <= 1, message)
    return next(iter(choices), None)


def roles(db):
    result = defaultdict(lambda: defaultdict(set))
    sql = """SELECT a.canonical_id,b.module_id,b.entity_kind,b.canonical_id FROM hub_contexts h
        JOIN hub_context_members am ON am.context_id=h.id JOIN hub_entity_bindings a ON a.id=am.entity_id
        JOIN hub_context_members bm ON bm.context_id=h.id JOIN hub_entity_bindings b ON b.id=bm.entity_id
        WHERE h.context_type_id='finance_transaction_context' AND a.module_id='soldi'
        AND a.entity_kind='transaction' AND a.lifecycle!='DELETED' AND b.lifecycle!='DELETED'
        AND ((b.module_id='people' AND b.entity_kind='person') OR (b.module_id='places' AND b.entity_kind='place'))"""
    for key, _, role, identity in db.execute(sql):
        result[key][role].add(identity)
    return result


def parties(w):
    # Read a display name only for a party actually referenced by the financial row.
    links = roles(w.src)
    stores = {}

    def add_store(key, brand):
        label = unique((r[0] for r in w.src.execute("SELECT nickname FROM places WHERE uuid=?", (key,))),
                       "Ambiguous store")
        need(label and label.strip(), "Missing store display name")
        w.put("finance_stores", w.key("store", key), label, w.key("chain", brand))
        stores[key] = label

    for r in records(w.src, "finance_stores"):
        add_store(r["placeId"], r["chainId"])

    def resolve(row, tx=None):
        contexts = links[tx]
        store = unique([row["placeId"], *contexts["place"]], "Ambiguous store link")
        if store and store not in stores:
            add_store(store, None)
            w.changes["added.finance_stores"] += 1
        public = unique([row["person_canonical_id"] or None, *contexts["person"]], "Ambiguous counterparty")
        identity = row["personId"]
        if public:
            matched = [r[0] for r in w.src.execute("SELECT id FROM contacts WHERE public_id=?", (public,))]
            need(len(matched) == 1, "Missing or ambiguous financial counterparty")
            identity = unique([identity, matched[0]], "Conflicting financial counterparty")
        label = ""
        if identity is not None:
            person = w.src.execute("""SELECT value FROM contact_fields WHERE contact_id=? AND field_type IN ('name','nickname')
                ORDER BY CASE field_type WHEN 'name' THEN 0 ELSE 1 END,is_primary DESC,position,id LIMIT 1""", (identity,)).fetchone()
            need(person and person[0].strip(), "Missing financial counterparty label")
            label = person[0]
            w.changes["localPartyLabel"] += 1
        return label, w.key("store", store)
    return resolve


def taxonomy(w):
    names, categories = {}, set()
    links = defaultdict(lambda: defaultdict(set))
    for r in records(w.src, "finance_tags"):
        label = string(r["name"])
        names[label] = w.key("tag", r["id"])
        w.put("finance_tags", names[label], label)
    for (namespace, label) in w.src.execute("SELECT namespace,name FROM hub_tags WHERE namespace IN ('soldi','soldi.category')"):
        string(label)
        if namespace == "soldi.category":
            categories.add(label)
        elif label not in names:
            names[label] = w.key("tagLabel", label)
            w.put("finance_tags", names[label], label)
            w.changes["added.finance_tags"] += 1
    for category in sorted(categories):
        w.put("categories", category)
    for kind, key, namespace, label in w.src.execute("""SELECT b.entity_kind,b.canonical_id,t.namespace,t.name
            FROM hub_entity_bindings b JOIN hub_tag_assignments a ON a.target_binding_id=b.id JOIN hub_tags t ON t.id=a.tag_id
            WHERE b.module_id='soldi' AND b.lifecycle!='DELETED' AND b.entity_kind IN ('transaction','recurrence')
            AND t.namespace IN ('soldi','soldi.category')"""):
        links[kind, key][namespace].add(label)
    handled = set()

    def category(kind, key):
        handled.add((kind, key))
        return unique(links[kind, key]["soldi.category"], "Several categories on one record")

    def assignments(transactions):
        need(not (set(links) - handled), "Orphan financial tag assignment")
        for kind in ("transaction", "recurrence"):
            table = f"finance_{kind}_tags"
            data = set()
            for r in records(w.src, table):
                item = r[kind + "Id"]
                key = transactions[item] if kind == "transaction" else w.key("recurrence", item)
                pair = (key, w.key("tag", r["tagId"]))
                need(pair not in data, "Duplicate tag link")
                data.add(pair)
            for (owner, key), fields in links.items():
                if kind != owner:
                    continue
                for name in fields["soldi"]:
                    pair = (w.key(kind, key), names[name])
                    if pair not in data:
                        w.changes["added." + table] += 1
                        data.add(pair)
                    else:
                        w.changes["sameTagInBothStores"] += 1
            for values in sorted(data):
                w.put(table, *values)
    return category, assignments


def finance(w, prefix):
    key, put = w.key, w.put
    for r in records(w.src, "finance_accounts"):
        put("finance_accounts", key("account", r["id"]), string(r["name"]), code(r["currency"]),
            amount(r["openingBalance"]), millis(r["openedAt"]), flag(r["included"]))
    for r in records(w.src, "finance_cards"):
        put("finance_cards", key("card", r["id"]), r["name"], r["network"], r["bank"], key("account", r["accountId"]),
            r["lastFour"], r["expiry"], r["manualStatus"], r["number"])
    for kind in ("product", "title", "chain"):
        table = "finance_" + kind + "s"
        for r in records(w.src, table):
            put(table, key(kind, r["id"]), string(r["name"]),)
    party = parties(w)
    category, assignments = taxonomy(w)
    for r in records(w.src, "finance_macros"):
        put("finance_macros", key("macro", r["id"]), r["title"], key("account", r["accountId"]), code(r["currency"]),
            millis(r["occurredAt"]), r["notes"], millis(r["createdAt"]))
    for r in records(w.src, "finance_recurrences"):
        label, place = party(r)
        charge = Decimal(amount(r["amount"]))
        need((charge > 0 if r["kind"] == "INCOME" else charge < 0), "Recurrence sign mismatch")
        if r["kind"] == "TRANSFER":
            need(Decimal(amount(r["targetAmount"])) > 0, "Invalid recurring transfer")
        put("finance_recurrences", key("recurrence", r["id"]), r["title"], amount(r["amount"]), code(r["currency"]),
            key("account", r["accountId"]), label, r["chain"], place, r["notes"], category("recurrence", r["id"]),
            r["dayOfMonth"], flag(r["lastBusinessDay"]), civil(r["startDate"]), civil(r["endDate"]), r["reminderDaysBefore"],
            flag(r["enabled"]), millis(r["createdAt"]), millis(r["updatedAt"]), r["kind"], key("account", r["targetAccountId"]),
            amount(r["targetAmount"], True), amount(r["quotedRate"], True), amount(r["feeAmount"], True), r["feeCurrency"], "MONTHLY")
    transactions, by_uuid = {}, {}
    for r in records(w.src, "finance_transactions"):
        label, place = party(r, r["uuid"])
        need(r["uuid"] not in by_uuid and r["id"] not in transactions, "Duplicate payment identity")
        tx = key("transaction", r["uuid"])
        transactions[r["id"]] = by_uuid[r["uuid"]] = tx
        put("finance_transactions", tx, key("account", r["accountId"]), key("title", r["titleId"]), amount(r["amount"]),
            code(r["currency"]), key("chain", r["chainId"]), place, flag(r["fromReceipt"]), r["notes"],
            millis(r["occurredAt"]), millis(r["createdAt"]), millis(r["updatedAt"]), label, key("macro", r["macroId"]),
            key("recurrence", r["recurrenceId"]), civil(r["occurrenceKey"]), millis(r["reminderAt"], True),
            category("transaction", r["uuid"]), None, None, None, None, None)
    lines = {}
    positions = Counter()
    line_total = defaultdict(Decimal)
    for r in records(w.src, "finance_line_items"):
        tx = transactions[r["transactionId"]]
        need(r["uuid"] not in lines, "Duplicate purchase row")
        q = Decimal(amount(r["quantity"]))
        need(q > 0, "Invalid quantity")
        lines[r["uuid"]] = tx
        put("finance_line_items", key("line", r["uuid"]), tx, r["name"], amount(r["quantity"]), amount(r["unitPrice"]),
            key("product", r["productId"]), positions[tx])
        positions[tx] += 1
        line_total[tx] += q * Decimal(r["unitPrice"])
    for tx, total in w.db.execute("SELECT id,amount FROM finance_transactions"):
        if tx in line_total and line_total[tx] != abs(Decimal(total)):
            w.changes["confirmedTotalRetainedDespiteLines"] += 1
    assignments(transactions)
    for r in records(w.src, "finance_transfers"):
        rate, fee = amount(r["quotedRate"], True), amount(r["feeAmount"], True)
        need((rate is None or Decimal(rate) > 0) and (fee is None or Decimal(fee) >= 0), "Invalid exchange rate or fee")
        put("finance_transfers", key("transfer", r["id"]), transactions[r["sourceTransactionId"]],
            transactions[r["targetTransactionId"]], rate, fee, r["feeCurrency"], millis(r["createdAt"]))
    for r in records(w.src, "finance_recurrence_overrides"):
        tx = None if r["transactionId"] is None else transactions[r["transactionId"]]
        put("finance_recurrence_overrides", key("recurrence", r["recurrenceId"]), civil(r["occurrenceDate"]),
            amount(r["amount"], True), amount(r["targetAmount"], True), flag(r["skipped"]), tx, millis(r["createdAt"]))
    originals(w, prefix, transactions, lines)
    for r in records(w.src, "finance_photo_index"):
        put("finance_photo_index", key("attachment", r["attachmentId"]), transactions[r["transactionId"]], r["sourceHash"],
            r["modelId"], r["modelVersion"], r["embedding"], r["ocrText"], r["labels"], r["status"],
            millis(r["createdAt"]), millis(r["updatedAt"]))
        w.excluded["externalPhotoReferenceAndError"] += 1
    for r in records(w.src, "finance_owned_items"):
        put("finance_owned_items", key("owned", r["uuid"]), transactions[r["sourceTransactionId"]], r["name"],
            key("attachment", r["primaryAttachmentId"]), millis(r["createdAt"]), millis(r["updatedAt"]),
            millis(r["archivedAt"], True), millis(r["disposedAt"], True))
    return by_uuid


def image_type(data):
    for signature, mime in ((b"\xff\xd8\xff", "jpeg"), (b"\x89PNG\r\n\x1a\n", "png"),
                            (b"GIF8", "gif"), (b"BM", "bmp"), (b"II*\x00", "tiff"), (b"MM\x00*", "tiff")):
        if data.startswith(signature):
            return "image/" + mime
    if data.startswith(b"RIFF") and data[8:12] == b"WEBP":
        return "image/webp"
    if data[4:8] == b"ftyp" and data[8:12] in (b"heic", b"heix", b"mif1", b"avif"):
        return "image/avif" if data[8:12] == b"avif" else "image/heic"
    return None


def originals(w, prefix, transactions, lines):
    files, chunks = (prefix + "_backup_finance_" + name for name in ("files", "chunks"))
    tables = {r[0] for r in w.src.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    need((files in tables) == (chunks in tables), "Missing file block table")
    if files in tables:
        need([r[1] for r in w.src.execute("PRAGMA table_info(" + quote(files) + ")")] == ["id","source","size","sha256"]
             and [r[1] for r in w.src.execute("PRAGMA table_info(" + quote(chunks) + ")")] == ["id","part","bytes"],
             "Unsupported financial file structure")
        need(not w.src.execute(f"""SELECT 1 FROM {quote(chunks)} c LEFT JOIN {quote(files)} f ON c.id=f.id
                                WHERE f.id IS NULL LIMIT 1""").fetchone(), "Orphan original block")
    attached = set()
    for r in records(w.src, "finance_attachments"):
        key, tx = r["id"], transactions[r["transactionId"]]
        w.private_issue = w.key("attachment", key)
        need(key not in attached, "Duplicate attachment")
        attached.add(key)
        need(files in tables, "Original missing. A URI or thumbnail is insufficient")
        metadata = list(w.src.execute(f"SELECT source,size,sha256 FROM {quote(files)} WHERE id=?", (key,)))
        need(len(metadata) == 1 and metadata[0][0] == r["uri"], "Missing or mismatched attachment source")
        _, size, digest = metadata[0]

        def parts():
            for n, (part, data) in enumerate(w.src.execute(
                    f"SELECT part,bytes FROM {quote(chunks)} WHERE id=? ORDER BY part", (key,))):
                need(type(part) is int and n == part, "Original block missing or repeated")
                yield data
        stream = parts()
        head = next(stream, b"")
        kind, line = r["kind"], None
        if kind.startswith("PHOTO_ITEM:"):
            owner = kind.split(":", 1)[1]
            need(lines.get(owner) == tx, "Item photo on wrong purchase")
            kind, line = "PHOTO_ITEM", w.key("line", owner)
        elif kind.startswith("PHOTO"):
            kind = "PHOTO"
        mime = r["mimeType"] or "application/octet-stream"
        if kind in ("PHOTO", "PHOTO_ITEM"):
            detected = image_type(head)
            need(detected and (mime in ("application/octet-stream", "image/*", "image/jpg", "image/heif") or mime == detected),
                 "Unknown or inconsistent original image type")
            mime = detected
        doc = w.key("document", key)
        w.document(doc, "Original " + doc, mime, count(size), digest, chain((head,), stream))
        w.put("finance_attachments", w.key("attachment", key), tx, kind, line, r["title"], doc, millis(r["createdAt"]))
        w.excluded["attachmentUri"] += 1
        w.private_issue = None
    if files in tables:
        need(w.src.execute("SELECT count(*) FROM " + quote(files)).fetchone()[0] == len(attached), "Unused original file")
