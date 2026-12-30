CREATE TABLE finance_accounts(
 id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL CHECK(length(trim(name))>0),
 currency TEXT NOT NULL CHECK(currency GLOB '[A-Z][A-Z][A-Z]'),
 opening_balance TEXT NOT NULL, opened_at_ms INTEGER NOT NULL,
 included INTEGER NOT NULL DEFAULT 1 CHECK(included IN (0,1)), UNIQUE(id,currency));
CREATE TABLE finance_cards(
 id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, network TEXT NOT NULL, bank TEXT NOT NULL,
 account_id TEXT REFERENCES finance_accounts(id) ON DELETE SET NULL, last_four TEXT NOT NULL,
 expiry TEXT NOT NULL, manual_status TEXT NOT NULL, number TEXT);
CREATE TABLE finance_products(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE);
CREATE TABLE finance_titles(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE);
CREATE TABLE finance_chains(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE);
CREATE TABLE finance_stores(
 id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, chain_id TEXT REFERENCES finance_chains(id));
CREATE TABLE finance_tags(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE);
CREATE TABLE categories(name TEXT PRIMARY KEY NOT NULL);
CREATE TABLE finance_macros(
 id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, account_id TEXT NOT NULL, currency TEXT NOT NULL,
 occurred_at_ms INTEGER NOT NULL, notes TEXT NOT NULL, created_at_ms INTEGER NOT NULL,
 FOREIGN KEY(account_id,currency) REFERENCES finance_accounts(id,currency));
CREATE TABLE finance_recurrences(
 id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, amount TEXT NOT NULL, currency TEXT NOT NULL,
 account_id TEXT NOT NULL, counterparty TEXT NOT NULL DEFAULT '', merchant TEXT NOT NULL DEFAULT '',
 store_id TEXT REFERENCES finance_stores(id), notes TEXT NOT NULL DEFAULT '',
 category TEXT REFERENCES categories(name) ON UPDATE CASCADE,
 day_of_month INTEGER CHECK(day_of_month BETWEEN 1 AND 31), last_weekday INTEGER NOT NULL CHECK(last_weekday IN (0,1)),
 start_day TEXT NOT NULL, end_day TEXT, reminder_days INTEGER CHECK(reminder_days>=0),
 enabled INTEGER NOT NULL CHECK(enabled IN (0,1)), created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL,
 kind TEXT NOT NULL CHECK(kind IN ('EXPENSE','INCOME','TRANSFER')), target_account TEXT REFERENCES finance_accounts(id),
 target_amount TEXT, quoted_rate TEXT, fee_amount TEXT, fee_currency TEXT,
 cadence TEXT NOT NULL DEFAULT 'MONTHLY' CHECK(cadence IN ('DAILY','WEEKLY','MONTHLY','YEARLY')),
 CHECK((kind='TRANSFER')=(target_account IS NOT NULL AND target_amount IS NOT NULL)),
 CHECK(target_account IS NULL OR target_account<>account_id),
 CHECK(end_day IS NULL OR end_day>=start_day),
 FOREIGN KEY(account_id,currency) REFERENCES finance_accounts(id,currency));
CREATE TABLE finance_recurrence_tags(
 recurrence_id TEXT NOT NULL REFERENCES finance_recurrences(id) ON DELETE CASCADE,
 tag_id TEXT NOT NULL REFERENCES finance_tags(id), PRIMARY KEY(recurrence_id,tag_id));
CREATE TABLE finance_transactions(
 id TEXT PRIMARY KEY NOT NULL, account_id TEXT NOT NULL, title_id TEXT REFERENCES finance_titles(id),
 amount TEXT NOT NULL, currency TEXT NOT NULL, chain_id TEXT REFERENCES finance_chains(id),
 store_id TEXT REFERENCES finance_stores(id), from_receipt INTEGER NOT NULL DEFAULT 0 CHECK(from_receipt IN (0,1)),
 notes TEXT NOT NULL DEFAULT '', occurred_at_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL,
 updated_at_ms INTEGER NOT NULL, counterparty TEXT NOT NULL DEFAULT '', macro_id TEXT REFERENCES finance_macros(id),
 recurrence_id TEXT REFERENCES finance_recurrences(id), occurrence_day TEXT, reminder_at_ms INTEGER,
 category TEXT REFERENCES categories(name) ON UPDATE CASCADE, card_id TEXT REFERENCES finance_cards(id) ON DELETE SET NULL,
 deleted_at_ms INTEGER, instalment_group TEXT, instalment_no INTEGER, instalment_count INTEGER,
 FOREIGN KEY(account_id,currency) REFERENCES finance_accounts(id,currency),
 UNIQUE(instalment_group,instalment_no));
CREATE INDEX transaction_dates ON finance_transactions(occurred_at_ms DESC,id);
CREATE INDEX account_dates ON finance_transactions(account_id,occurred_at_ms);
CREATE INDEX occurrence_lookup ON finance_transactions(recurrence_id,occurrence_day);
CREATE TABLE finance_line_items(
 id TEXT PRIMARY KEY NOT NULL, transaction_id TEXT NOT NULL REFERENCES finance_transactions(id) ON DELETE CASCADE,
 name TEXT NOT NULL, quantity TEXT NOT NULL, unit_price TEXT NOT NULL, product_id TEXT REFERENCES finance_products(id),
 position INTEGER NOT NULL, UNIQUE(id,transaction_id));
CREATE INDEX item_owner ON finance_line_items(transaction_id,position);
CREATE TABLE finance_transaction_tags(
 transaction_id TEXT NOT NULL REFERENCES finance_transactions(id) ON DELETE CASCADE,
 tag_id TEXT NOT NULL REFERENCES finance_tags(id), PRIMARY KEY(transaction_id,tag_id));
CREATE TABLE finance_transfers(
 id TEXT PRIMARY KEY NOT NULL, source_id TEXT NOT NULL UNIQUE REFERENCES finance_transactions(id),
 target_id TEXT NOT NULL UNIQUE REFERENCES finance_transactions(id), quoted_rate TEXT, fee_amount TEXT,
 fee_currency TEXT, created_at_ms INTEGER NOT NULL, CHECK(source_id<>target_id));
CREATE TABLE finance_recurrence_overrides(
 recurrence_id TEXT NOT NULL REFERENCES finance_recurrences(id) ON DELETE CASCADE,
 occurrence_day TEXT NOT NULL, amount TEXT, target_amount TEXT, skipped INTEGER NOT NULL CHECK(skipped IN (0,1)),
 transaction_id TEXT REFERENCES finance_transactions(id) ON DELETE SET NULL, created_at_ms INTEGER NOT NULL,
 PRIMARY KEY(recurrence_id,occurrence_day));
CREATE TABLE finance_attachments(
 id TEXT PRIMARY KEY NOT NULL, transaction_id TEXT NOT NULL REFERENCES finance_transactions(id),
 kind TEXT NOT NULL, line_id TEXT, title TEXT NOT NULL, document_id TEXT NOT NULL UNIQUE REFERENCES local_documents(id),
 created_at_ms INTEGER NOT NULL, UNIQUE(id,transaction_id),
 CHECK((kind='PHOTO_ITEM')=(line_id IS NOT NULL)),
 FOREIGN KEY(line_id,transaction_id) REFERENCES finance_line_items(id,transaction_id) DEFERRABLE INITIALLY DEFERRED);
CREATE TABLE finance_photo_index(
 attachment_id TEXT PRIMARY KEY NOT NULL, transaction_id TEXT NOT NULL, source_hash TEXT NOT NULL,
 model_id TEXT NOT NULL, model_version TEXT NOT NULL, embedding BLOB, ocr_text TEXT NOT NULL,
 labels TEXT NOT NULL, status TEXT NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL,
 FOREIGN KEY(attachment_id,transaction_id) REFERENCES finance_attachments(id,transaction_id) ON DELETE CASCADE);
CREATE TABLE finance_owned_items(
 id TEXT PRIMARY KEY NOT NULL, transaction_id TEXT NOT NULL REFERENCES finance_transactions(id),
 name TEXT NOT NULL, primary_attachment TEXT REFERENCES finance_attachments(id) ON DELETE SET NULL,
 created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, archived_at_ms INTEGER, disposed_at_ms INTEGER);
CREATE TABLE budgets(
 month TEXT NOT NULL, currency TEXT NOT NULL, amount TEXT NOT NULL, PRIMARY KEY(month,currency));
CREATE TABLE saved_searches(name TEXT PRIMARY KEY NOT NULL, query TEXT NOT NULL);
CREATE TABLE bank_mapping(
 account TEXT NOT NULL, currency TEXT NOT NULL, ledger_account TEXT NOT NULL, card_id TEXT REFERENCES finance_cards(id) ON DELETE SET NULL,
 PRIMARY KEY(account,currency), FOREIGN KEY(ledger_account,currency) REFERENCES finance_accounts(id,currency));
CREATE TABLE bank_matches(
 account TEXT NOT NULL, movement TEXT NOT NULL, transaction_id TEXT NOT NULL UNIQUE REFERENCES finance_transactions(id),
 origin TEXT NOT NULL CHECK(origin IN ('manual','import')), PRIMARY KEY(account,movement));
CREATE TABLE statement_history(
 account TEXT NOT NULL, movement TEXT NOT NULL, bank TEXT NOT NULL, observed_at_ms INTEGER NOT NULL,
 amount TEXT NOT NULL, currency TEXT NOT NULL, status TEXT NOT NULL, booking_day TEXT, description TEXT,
 PRIMARY KEY(account,movement,observed_at_ms));
CREATE INDEX statement_days ON statement_history(observed_at_ms DESC);
CREATE TABLE balance_history(
 account TEXT NOT NULL, bank TEXT NOT NULL, observed_at_ms INTEGER NOT NULL, currency TEXT NOT NULL,
 kind TEXT NOT NULL, amount TEXT NOT NULL, reference_day TEXT, changed_at_ms INTEGER);
CREATE TABLE bank_archive(
 id TEXT PRIMARY KEY NOT NULL, account TEXT NOT NULL, bank TEXT NOT NULL, kind TEXT NOT NULL,
 observed_at_ms INTEGER NOT NULL, document_id TEXT NOT NULL UNIQUE REFERENCES local_documents(id));
CREATE TABLE bank_archive_entries(
 archive_id TEXT NOT NULL REFERENCES bank_archive(id) ON DELETE CASCADE, position INTEGER NOT NULL,
 movement TEXT, card_id TEXT REFERENCES finance_cards(id) ON DELETE SET NULL, PRIMARY KEY(archive_id,position));
CREATE TABLE subscriptions(
 id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, amount TEXT, currency TEXT, renewal_at_ms INTEGER,
 expires_at_ms INTEGER, period TEXT, status TEXT NOT NULL, confirmed INTEGER NOT NULL DEFAULT 1,
 bank_reference TEXT, document_id TEXT REFERENCES local_documents(id));
CREATE TABLE mail_receipts(
 id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, merchant TEXT, order_number TEXT, amount TEXT, currency TEXT,
 received_at_ms INTEGER NOT NULL, purchase_day TEXT, bank_reference TEXT, excluded INTEGER NOT NULL DEFAULT 0,
 transaction_id TEXT UNIQUE REFERENCES finance_transactions(id));
CREATE TABLE purchase_evidence(
 id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, document_id TEXT NOT NULL UNIQUE REFERENCES local_documents(id),
 saved_at_ms INTEGER NOT NULL);
CREATE TABLE payment_reminders(
 reminder_key TEXT PRIMARY KEY NOT NULL, due_at_ms INTEGER NOT NULL, delivered_at_ms INTEGER NOT NULL);
CREATE TABLE subscription_matches(
 subscription_id TEXT NOT NULL REFERENCES subscriptions(id) ON DELETE CASCADE,
 account TEXT NOT NULL, movement TEXT NOT NULL, PRIMARY KEY(account,movement));
CREATE TABLE bank_card_links(
 account TEXT NOT NULL, card_id TEXT NOT NULL REFERENCES finance_cards(id) ON DELETE CASCADE,
 PRIMARY KEY(account,card_id));
CREATE TABLE visual_vectors(
 attachment_id TEXT PRIMARY KEY NOT NULL REFERENCES finance_attachments(id) ON DELETE CASCADE,
 model_version TEXT NOT NULL, source_digest BLOB NOT NULL CHECK(length(source_digest)=32),
 embedding BLOB NOT NULL CHECK(length(embedding)=2048), indexed_at_ms INTEGER NOT NULL);
