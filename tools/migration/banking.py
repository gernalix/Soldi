"""Financial preference allowlists. No transport, connection settings or consent are imported."""
from __future__ import annotations

import re
from collections import defaultdict
from decimal import Decimal

from contract import amount, array, civil, code, iso_ms, need, obj, sha, string, wire
from ledger import unique

ACCOUNT = re.compile(r"[A-Za-z0-9_-]{1,128}")
STATUSES = ("BOOK", "PDNG", "RJCT", "CNCL", "HOLD", "SCHD", "OTHR")
ALLOWED = set("""transactions balances account account_id type name details currency currencies
    transaction_id id bank transaction_amount amount status balance_amount balance_type
    balance_after_transaction reference_date last_change_date_time last_changed_at
    booking_date value_date transaction_date trade_date entry_reference end_to_end_id
    account_servicer_reference credit_debit_indicator description direction remittance_information
    transaction_details additional_transaction_information additional_information
    exchange_rate source_currency target_currency unit_currency rate currency_exchange
    bank_transaction_code code sub_code proprietary_bank_transaction_code proprietary_code
    creditor debtor creditor_account debtor_account identification scheme_name issuer
    debtor_account_additional_identification creditor_account_additional_identification
    merchant_category_code merchant_name account_name reference_number transaction_status
    charges charges_amount booking_date_time original_amount transaction_currency
    instructed_amount interest reversal_indicator expiry_date booked pending value
    account_type cash_account_type product resource_id iban bban bic account_number
    account_identification account_additional_identification credit_limit balance
    booked_balance available_balance bank_name company_name country purpose_code
    transaction_type payment_information_id mandate_id financial_institution_id
    additional_details counterparties last_four title payment_method""".split())
SECRET = re.compile(r"(?i)(password|credential|secret|consent|token|assertion|api.?key|private.?key|passcode|"
                    r"auth(?:orization|entication)?|cookie|session|bearer|signature|access.?key|"
                    r"certificat|refresh.?key|client.?id|redirect|url|endpoint|continuation|pin$|cvv|cvc)")


def safe_text(value):
    need(not re.search(r"(?i)(bearer\s+\S+|https?://|-----BEGIN |(?:token|secret|password|api.?key)\s*[=:]|"
                       r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)", value),
         "Ambiguous private material in financial archive")
    return value


def account(value):
    need(ACCOUNT.fullmatch(string(value, 128)), "Unsupported bank account reference")
    return value


def reference(value):
    return safe_text(string(value, 256))


def safe_payload(w, payload):
    """Preserve original bytes for purely financial responses. Project mixed envelopes."""
    removed = 0

    def clean(value):
        nonlocal removed
        if type(value) is list:
            return [clean(v) for v in value]
        if type(value) is dict:
            out = {}
            for key, v in value.items():
                if SECRET.search(key) or key not in ALLOWED:
                    removed += 1
                    continue
                out[key] = clean(v)
            return out
        if isinstance(value, Decimal):
            return amount(value)
        if isinstance(value, str):
            safe_text(value)
        return value

    body = obj(payload)
    result = clean(body)
    need(result or not body, "No recognised financial content in archive")
    if removed:
        w.excluded["privateOrUnlistedBankFields"] += removed
        w.changes["financialDocumentProjection"] += 1
        return result, wire(result).encode()
    w.changes["verbatimHistoricalDocument"] += 1
    return result, payload.encode()


def card_suffixes(bank, row):
    found = set()
    pattern = r"[*•●xX]{2,}[ -]*(\d{4})\b"
    for role in ("debtor", "creditor"):
        for card in row.get(role + "_account_additional_identification") or []:
            kind = str(card.get("issuer")) + " " + str(card.get("scheme_name"))
            if re.search(r"(?i)\b(card|kort|visa|mastercard|maestro|carta|pan)\b", kind):
                match = re.fullmatch(r"(?:[*•●xX]{2,}[ -]*)?([0-9]{4})", str(card.get("identification")))
                if match:
                    found.add(match[1])
    creditor = set(re.findall(pattern, str((row.get("creditor") or {}).get("name"))))
    text = set(re.findall(pattern, str(row.get("remittance_information"))))
    found |= creditor & text
    return found


def archive(w, namespace, envelope, references, card_links):
    row = obj(envelope)
    body = string(row["payload_json"], 64 << 20)
    need(sha(body.encode()) == row["sha256"], "Historical response digest mismatch")
    bank, external, kind = safe_text(string(row["bank"], 256)), account(row["account_id"]), row["kind"]
    need(kind in ("session_account", "account_details", "balances", "transactions_page", "transaction_details"),
         "Unsupported bank response kind")
    observed = iso_ms(row["observed_at"])
    content, raw = safe_payload(w, body)
    doc, key = w.key("rawFile", namespace), w.key("raw", namespace)
    w.binary(doc, "Bank statement " + key + ".json", "application/json", raw)
    w.put("bank_archive", key, external, bank, kind, observed, doc)
    items = ([content] if kind == "transaction_details" else
             array(content.get("transactions", [])) if kind == "transactions_page" else [])
    ids = row.get("transaction_ids")
    if ids is not None:
        need(len(array(ids)) == len(items), "Positional bank archive mismatch")
    for pos, entry in enumerate(items):
        movement = reference(ids[pos]) if ids and ids[pos] else None
        if movement:
            references[external + ":" + movement] = (external, movement)
        match = unique(card_suffixes(bank, entry), "Ambiguous card evidence")
        card = None
        if match:
            candidates = [x[0] for x in w.db.execute(
                "SELECT id FROM finance_cards WHERE lower(bank)=lower(?) AND last_four=?", (bank, match))]
            card = unique(candidates, "Ambiguous bank card")
            if not card:
                # A bank and suffix identify an observation, never a full number or a default charge route.
                card = w.key("observedCard", wire([bank.lower(), match]))
                w.put("finance_cards", card, "Observed card", "", bank, None, match, "", "", None)
                w.changes["added.finance_cards"] += 1
                w.changes["maskedCardFromStatement"] += 1
            card_links.add((external, card))
        w.put("bank_archive_entries", key, pos, movement, card)


def normalized(w, settings, by_uuid, references):
    cache = obj(settings["cache"]) if settings.get("cache") else None
    state = obj(settings["reconciliation"]) if settings.get("reconciliation") else {}
    if not cache:
        need(not any(state.get(field) for field in ("account_links", "accepted_suggestions", "matched_transactions")),
             "Reconciliation without a bank snapshot")
        return {}
    meta = obj(cache["cache"])
    stamp = iso_ms(meta["fetched_at"])
    need(stamp and stamp > 0 and meta.get("complete") is True and not cache.get("partial_accounts")
         and not meta.get("last_error"), "Incomplete bank snapshot. Preserve the last full copy")
    # Staleness denotes age of a complete historical copy. Never replace a newer snapshot in the app.
    if meta.get("stale"):
        w.changes["datedOfflineCopy"] += 1
    w.put("bank_reading", 1, stamp, stamp, None, 1)
    w.changes["bankAcquisitionTimeFromLastCompleteFetch"] += 1
    banks, mapping, movements = {}, {}, {}
    accounts, balances, items = (array(cache[name]) for name in ("accounts", "balances", "transactions"))
    need(len(accounts) <= 512 and len(balances) <= 4096 and len(items) <= 100000, "Bank data exceeds native limits")
    for item in accounts:
        external, bank = account(item["id"]), safe_text(string(item["bank"], 256))
        need(external not in banks, "Duplicate bank account")
        banks[external] = bank
        currencies = [code(part) for part in array(item["currencies"])]
        w.put("bank_account", external, bank, ",".join(currencies))
        w.bank_dates[external] = stamp
    for item in balances:
        external, kind = account(item["account_id"]), item["type"]
        need(banks[external] == item["bank"] and re.fullmatch(r"[A-Z]{4}", kind), "Bank balance identity mismatch")
        value, currency = amount(item["amount"]), code(item["currency"])
        day, changed = civil(item.get("reference_date")), iso_ms(item.get("last_changed_at"))
        w.put("bank_balance", external, kind, value, currency, day, changed)
        w.put("balance_history", external, banks[external], stamp, currency, kind, value, day, changed)
    for item in items:
        external, movement = account(item["account_id"]), reference(item["id"])
        value, currency = amount(item["amount"]), code(item["currency"])
        direction, status, day = item["direction"], item["status"], civil(item.get("date"))
        description = item.get("description")
        if description is not None:
            safe_text(string(description, 4096, True))
        need(banks[external] == item["bank"] and status in STATUSES and
             ((direction == "DBIT" and Decimal(value) <= 0) or (direction == "CRDT" and Decimal(value) >= 0)),
             "Ambiguous bank transaction")
        composite = external + ":" + movement
        need(composite not in movements, "Duplicate provider transaction")
        movements[composite] = (value, currency, status)
        references[composite] = (external, movement)
        w.put("bank_movement", external, movement, value, currency, direction, status, day, description)
        w.put("statement_history", external, movement, banks[external], stamp, value, currency, status, day, description)
    for external, old in obj(state.get("account_links", {})).items():
        need(external in banks, "Linked bank account missing")
        target = w.key("account", old)
        unit = w.db.execute("SELECT currency FROM finance_accounts WHERE id=?", (target,)).fetchone()
        need(unit, "Linked local account missing")
        mapping[external] = target
        w.put("bank_mapping", external, unit[0], target, None)
    matched = {}
    for field in ("accepted_suggestions", "matched_transactions"):
        for name, old in obj(state.get(field, {})).items():
            need(name in references and old in by_uuid and name not in matched, "Unresolved bank match")
            external, movement = references[name]
            target = by_uuid[old]
            if name in movements:
                value, unit, status = movements[name]
                row = w.db.execute("SELECT account_id,amount,currency FROM finance_transactions WHERE id=?", (target,)).fetchone()
                need(status == "BOOK" and row[0] == mapping.get(external) and Decimal(row[1]) == Decimal(value)
                     and row[2] == unit, "Ambiguous or pending bank match")
            w.put("bank_matches", external, movement, target, "import" if field == "accepted_suggestions" else "manual")
            matched[name] = target
    return matched


def mail(w, catalog, references, matched):
    links, excluded = obj(catalog.get("links", {})), set(catalog.get("excluded", []))
    saved = set()
    for item in array(catalog.get("receipts", [])):
        if item.get("kind", "receipt") != "receipt":
            w.excluded["nonFinancialMail"] += 1
            continue
        key = item["id"]
        need(key not in saved, "Duplicate receipt")
        saved.add(key)
        link = links.get(key)
        need(not link or link in references, "Unresolved receipt match")
        currency = code(item["currency"]) if item.get("currency") else None
        w.put("mail_receipts", w.key("receipt", key), item["subject"], item.get("merchant"), item.get("order"),
              amount(item.get("amount"), True), currency, iso_ms(item["received"]), civil(item.get("date")),
              link, int(key in excluded), matched.get(link))
    need(set(links) <= saved, "Unresolved receipt link")


def price_of(pricing):
    if isinstance(pricing, list):
        repeated = [part for part in pricing if part.get("repeatedPricing")]
        need(len(repeated) <= 1, "Several recurring prices")
        pricing = repeated[0] if repeated else {}
    money = pricing.get("price")
    unit, total = pricing.get("currencyCode"), None
    if isinstance(money, dict) and "units" in money:
        unit = money.get("currencyCode", unit)
        total = Decimal(money["units"]) + Decimal(money.get("nanos", 0)).scaleb(-9)
    elif "priceMicros" in pricing:
        total = Decimal(pricing["priceMicros"]).scaleb(-6)
    elif "amount" in pricing:
        total = Decimal(pricing["amount"])
    elif isinstance(money, str):
        match = re.fullmatch(r"([A-Z]{3})\s+([\d,.]+)", money)
        if match:
            unit, total = match[1], Decimal(match[2].replace(",", ""))
        else:
            total = Decimal(money)
    elif money is not None:
        need(False, "Unknown price model")
    period = pricing.get("period", pricing.get("billingPeriod"))
    if isinstance(period, dict):
        suffix = {"DAY":"D", "MONTH":"M", "WEEK":"W", "YEAR":"Y"}[period["unit"]]
        period = "P" + str(period["count"]) + suffix
    if period:
        need(re.fullmatch(r"P(?:\d+Y)?(?:\d+M)?(?:\d+W)?(?:\d+D)?", period) and period != "P", "Unknown billing period")
    return (amount(format(total,"f")) if total is not None else None, code(unit) if unit else None, period)


def subscriptions(w, catalog, references):
    keys = {}
    pending = set(catalog.get("unconfirmedKeys", []))
    for item in array(catalog.get("subscriptions", [])):
        r = obj(item.get("subscription", item))
        doc = obj(r["doc"])
        source = wire(r)
        ident = (r.get("subscriptionId") or doc.get("docid") or doc.get("docId") or doc.get("id")
                 or doc.get("packageName") or (doc.get("documentId") or {}).get("packageName"))
        alias = sha(ident.encode()) if ident else "snapshot:" + sha(source.encode())
        need(alias not in keys, "Duplicate subscription identity")
        # A digest is the same key used by the local offline JSON importer.
        keys[alias] = alias
        total, currency, period = price_of(r.get("pricing", {}))
        w.put("subscriptions", alias, string(doc["title"]), total, currency, iso_ms(r.get("renewalDate")),
              iso_ms(r.get("expirationDate")), period, r.get("state", "UNKNOWN"), int(alias not in pending), None, None)
    need(pending <= set(keys), "Unknown subscription status")
    for name, key in obj(catalog.get("links", {})).items():
        need(name in references and key in keys, "Unknown subscription link")
        w.put("subscription_matches", keys[key], *references[name])


def project_preferences(w, by_uuid):
    data, references, card_links = {}, {}, set()
    for name, text in w.src.execute("""SELECT namespace,json FROM hub_preferences WHERE namespace GLOB 'soldi.*'
                                      OR namespace GLOB 'soldi_*' ORDER BY namespace"""):
        if name.startswith("soldi.banking.raw.v1."):
            archive(w, name, text, references, card_links)
        elif name in ("soldi.banking.v1", "soldi.gmail.v1", "soldi.play_subscriptions.v1", "soldi_view_v2",
                      "soldi_receipt_product_aliases"):
            need(name not in data, "Duplicate preference namespace")
            data[name] = obj(text)
        elif name in ("soldi.banking.raw.cursor.v1", "soldi_receipt_import", "soldi_banking"):
            w.excluded["serviceStateOrConsent"] += 1
        else:
            need(False, "Unknown product preference namespace")
    for pair in sorted(card_links):
        w.put("bank_card_links", *pair)
    for key, value in data.get("soldi_view_v2", {}).items():
        if key in ("daily_balance", "hide_future", "ignore_transfers", "show_account_currency", "group_by_day"):
            need(type(value) is bool, "Invalid view preference")
            w.put("local_settings", key, str(value).lower())
        else:
            w.excluded["nonPortableViewState"] += 1
    for key, value in data.get("soldi_receipt_product_aliases", {}).items():
        need(key.startswith("alias:"), "Unknown receipt preference")
        w.put("local_settings", key, string(value))
    matched = normalized(w, data.get("soldi.banking.v1", {}), by_uuid, references)
    mail(w, obj(data.get("soldi.gmail.v1", {}).get("catalog", {})), references, matched)
    subscriptions(w, obj(data.get("soldi.play_subscriptions.v1", {}).get("catalog", {})), references)
