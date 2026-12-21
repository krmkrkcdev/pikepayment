-- When the provider moved the money, by the provider's clock. Its settlement file is cut by the same clock,
-- so an operation around midnight belongs to the same day on both sides.
ALTER TABLE journal_entry ADD COLUMN processed_at timestamptz;
CREATE INDEX journal_entry_processed_idx ON journal_entry (processed_at) WHERE processed_at IS NOT NULL;

-- The provider's settlement files, line by line.
CREATE TABLE settlement_line (
    file_date      date NOT NULL,
    line_no        integer NOT NULL,
    transaction_id uuid NOT NULL,
    reference      text NOT NULL,
    amount         bigint NOT NULL CHECK (amount > 0),
    currency       char(3) NOT NULL,
    PRIMARY KEY (file_date, line_no)
);

CREATE TABLE reconciliation_difference (
    file_date         date NOT NULL,
    kind              text NOT NULL,
    reference         text NOT NULL,
    ledger_amount     bigint,
    ledger_currency   char(3),
    provider_amount   bigint,
    provider_currency char(3),
    PRIMARY KEY (file_date, kind, reference)
);

GRANT SELECT, INSERT ON settlement_line, reconciliation_difference TO ledger_app;
-- Fresh statistics before a million new rows are joined.
GRANT MAINTAIN ON settlement_line TO ledger_app;
