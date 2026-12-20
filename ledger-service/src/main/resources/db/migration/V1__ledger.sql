-- Accounts. The id is derived from the code by the application, so it needs no lookup.
CREATE TABLE account (
    id          uuid PRIMARY KEY,
    code        text NOT NULL UNIQUE,
    type        text NOT NULL,
    merchant_id uuid,
    currency    char(3) NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, currency)
);

-- One business event. "reference" is the idempotency key: the same event is booked once.
CREATE TABLE journal_entry (
    id           uuid PRIMARY KEY,
    reference    text NOT NULL UNIQUE,
    kind         text NOT NULL,
    payment_id   uuid,
    reverses     uuid UNIQUE REFERENCES journal_entry (id),
    content_hash bytea NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    created_tx   xid8 NOT NULL DEFAULT pg_current_xact_id()
);
CREATE INDEX journal_entry_payment_idx ON journal_entry (payment_id);

CREATE TABLE posting (
    entry_id   uuid NOT NULL REFERENCES journal_entry (id),
    line_no    smallint NOT NULL,
    account_id uuid NOT NULL,
    direction  char(1) NOT NULL CHECK (direction IN ('D', 'C')),
    amount     bigint NOT NULL CHECK (amount > 0),
    currency   char(3) NOT NULL,
    PRIMARY KEY (entry_id, line_no),
    -- A line cannot book dollars on a lira account.
    FOREIGN KEY (account_id, currency) REFERENCES account (id, currency)
);
CREATE INDEX posting_account_idx ON posting (account_id);

-- Derived data: the sum of an account's slots is its balance. Rebuildable from posting.
CREATE TABLE account_balance (
    account_id uuid NOT NULL REFERENCES account (id),
    slot       smallint NOT NULL,
    balance    bigint NOT NULL,
    PRIMARY KEY (account_id, slot)
) WITH (fillfactor = 70);

-- Rule 1: every entry has at least two lines, and debits equal credits per currency.
-- Deferred to commit, because an entry is unbalanced while its lines are being inserted.
CREATE FUNCTION check_entry_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    lines integer;
BEGIN
    SELECT count(*) INTO lines FROM posting WHERE entry_id = NEW.id;
    IF lines < 2 THEN
        RAISE EXCEPTION 'journal entry % has % line(s), at least 2 are required', NEW.id, lines
            USING ERRCODE = 'check_violation';
    END IF;
    IF EXISTS (SELECT 1 FROM posting WHERE entry_id = NEW.id GROUP BY currency
               HAVING sum(CASE direction WHEN 'D' THEN amount ELSE -amount END) <> 0) THEN
        RAISE EXCEPTION 'journal entry % is not balanced', NEW.id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER journal_entry_balanced
    AFTER INSERT ON journal_entry DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_entry_balanced();

-- Rule 2: lines are added only by the transaction that created the entry. Together with
-- rule 1 this closes an entry for good: the check above runs once, when nothing can follow.
CREATE FUNCTION stamp_entry_tx() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.created_tx := pg_current_xact_id();
    RETURN NEW;
END $$;
CREATE TRIGGER journal_entry_stamp BEFORE INSERT ON journal_entry
    FOR EACH ROW EXECUTE FUNCTION stamp_entry_tx();

CREATE FUNCTION check_entry_open() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM journal_entry
                   WHERE id = NEW.entry_id AND created_tx = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'journal entry % is closed', NEW.entry_id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER posting_entry_open BEFORE INSERT ON posting
    FOR EACH ROW EXECUTE FUNCTION check_entry_open();

-- Rule 3: history is never rewritten. The grants below already stop the application;
-- these triggers also stop the owner from doing it by accident.
CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = 'insufficient_privilege';
END $$;
CREATE TRIGGER journal_entry_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON journal_entry
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER posting_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON posting
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();

GRANT SELECT, INSERT ON account, journal_entry, posting TO ledger_app;
GRANT SELECT, INSERT, UPDATE ON account_balance TO ledger_app;
