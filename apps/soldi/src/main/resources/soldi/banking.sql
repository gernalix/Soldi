CREATE TABLE bank_reading(
            singleton INTEGER PRIMARY KEY CHECK(singleton=1),
            fetched_at_ms INTEGER NOT NULL CHECK(fetched_at_ms>0),
            pulled_at_ms INTEGER NOT NULL CHECK(pulled_at_ms>0),
            eligible_at_ms INTEGER, has_history INTEGER NOT NULL CHECK(has_history IN (0,1)));
CREATE TABLE bank_account(
            id TEXT NOT NULL PRIMARY KEY CHECK(length(id) BETWEEN 1 AND 128),
            bank TEXT NOT NULL CHECK(length(bank) BETWEEN 1 AND 256),
            currencies TEXT NOT NULL CHECK(length(currencies)<=512));
CREATE TABLE bank_balance(
            account TEXT NOT NULL REFERENCES bank_account(id) ON DELETE CASCADE,
            kind TEXT NOT NULL CHECK(length(kind)=4), amount TEXT NOT NULL CHECK(length(amount)<=54),
            currency TEXT NOT NULL CHECK(length(currency)=3), reference_day TEXT, changed_at_ms INTEGER);
CREATE TABLE bank_movement(
            account TEXT NOT NULL REFERENCES bank_account(id) ON DELETE CASCADE,
            id TEXT NOT NULL CHECK(length(id) BETWEEN 1 AND 256),
            amount TEXT NOT NULL CHECK(length(amount)<=54), currency TEXT NOT NULL CHECK(length(currency)=3),
            direction TEXT NOT NULL CHECK(direction IN ('CRDT','DBIT')),
            status TEXT NOT NULL CHECK(length(status)=4), booking_day TEXT,
            description TEXT CHECK(length(description)<=4096),
            PRIMARY KEY(account,id));
CREATE INDEX bank_movement_date ON bank_movement(booking_day DESC,account,id);
CREATE INDEX bank_balance_account ON bank_balance(account);
