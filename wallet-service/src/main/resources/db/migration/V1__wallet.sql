CREATE TABLE app_user (
    id            uuid PRIMARY KEY,
    -- Stored in lower case, so Ayse@x and ayse@x are one user.
    email         text NOT NULL UNIQUE CHECK (email = lower(email)),
    name          text NOT NULL,
    password_hash text NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- Only a hash of the token is stored: a copy of this table does not let anybody log in.
CREATE TABLE user_session (
    token_hash bytea PRIMARY KEY,
    user_id    uuid NOT NULL REFERENCES app_user (id),
    expires_at timestamptz NOT NULL
);
CREATE INDEX user_session_user_idx ON user_session (user_id);
CREATE INDEX user_session_expiry_idx ON user_session (expires_at);

-- Every request to move money, and what became of it. The money itself is only in the ledger:
-- there is no balance column here, so there is nothing that could disagree with the ledger.
CREATE TABLE money_request (
    id              uuid PRIMARY KEY,
    type            text NOT NULL CHECK (type IN ('TRANSFER', 'TOP_UP', 'WITHDRAWAL')),
    user_id         uuid NOT NULL REFERENCES app_user (id),
    -- The receiver of a transfer.
    counterparty_id uuid REFERENCES app_user (id),
    amount          bigint NOT NULL CHECK (amount > 0),
    currency        char(3) NOT NULL,
    note            text,
    -- The same key from the same user means the same request, however often it arrives.
    idempotency_key text NOT NULL,
    -- What the request asked for, to recognise a key that comes back with a different request.
    fingerprint     text NOT NULL,
    status          text NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    reason          text,
    attempts        integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz,
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    UNIQUE (user_id, idempotency_key),
    CHECK ((type = 'TRANSFER') = (counterparty_id IS NOT NULL)),
    CHECK (counterparty_id <> user_id),
    CHECK ((status = 'PENDING') = (next_attempt_at IS NOT NULL))
);
CREATE INDEX money_request_user_idx ON money_request (user_id, created_at DESC);
CREATE INDEX money_request_counterparty_idx ON money_request (counterparty_id);
CREATE INDEX money_request_pending_idx ON money_request (next_attempt_at) WHERE status = 'PENDING';

GRANT SELECT, INSERT ON app_user TO wallet_app;
GRANT SELECT, INSERT, DELETE ON user_session TO wallet_app;
GRANT SELECT, INSERT, UPDATE ON money_request TO wallet_app;
