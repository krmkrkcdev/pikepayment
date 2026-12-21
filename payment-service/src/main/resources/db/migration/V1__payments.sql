CREATE TABLE merchant (
    id               uuid PRIMARY KEY,
    name             text NOT NULL,
    api_key_hash     bytea NOT NULL UNIQUE,
    commission_bps   integer NOT NULL CHECK (commission_bps BETWEEN 0 AND 10000),
    commission_fixed bigint NOT NULL CHECK (commission_fixed >= 0),
    created_at       timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE payment (
    id              uuid PRIMARY KEY,
    merchant_id     uuid NOT NULL REFERENCES merchant (id),
    amount          bigint NOT NULL CHECK (amount > 0),
    currency        char(3) NOT NULL,
    commission      bigint NOT NULL CHECK (commission BETWEEN 0 AND amount),
    card_token      text NOT NULL,
    auto_capture    boolean NOT NULL,
    status          text NOT NULL,
    status_reason   text,
    refunded_amount bigint NOT NULL DEFAULT 0 CHECK (refunded_amount BETWEEN 0 AND amount),
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL
);
CREATE INDEX payment_merchant_idx ON payment (merchant_id, created_at DESC);
CREATE INDEX payment_open_idx ON payment (status)
    WHERE status NOT IN ('COMPLETED', 'DECLINED', 'FAILED', 'VOIDED');

-- Why a payment is where it is. Append-only.
CREATE TABLE payment_transition (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id  uuid NOT NULL REFERENCES payment (id),
    from_status text,
    to_status   text NOT NULL,
    reason      text,
    created_at  timestamptz NOT NULL
);
CREATE INDEX payment_transition_payment_idx ON payment_transition (payment_id);

-- One row per request we intend to send to the provider, written BEFORE it is sent.
-- A crash therefore leaves an IN_FLIGHT row behind, and recovery treats it like a timeout.
CREATE TABLE provider_operation (
    id              uuid PRIMARY KEY,
    payment_id      uuid NOT NULL REFERENCES payment (id),
    type            text NOT NULL,
    attempt         integer NOT NULL,
    amount          bigint NOT NULL,
    status          text NOT NULL,
    valid_until     timestamptz,
    next_check_at   timestamptz,
    checks          integer NOT NULL DEFAULT 0,
    give_up_at      timestamptz,
    transaction_id  uuid,
    decline_code    text,
    processed_at    timestamptz,
    created_at      timestamptz NOT NULL,
    UNIQUE (payment_id, type, attempt)
);
CREATE INDEX provider_operation_due_idx ON provider_operation (next_check_at) WHERE status = 'IN_FLIGHT';
CREATE INDEX provider_operation_planned_idx ON provider_operation (created_at) WHERE status = 'PLANNED';

-- Written in the same transaction as the payment, so a key without a payment cannot exist.
CREATE TABLE idempotency_key (
    merchant_id     uuid NOT NULL REFERENCES merchant (id),
    key             text NOT NULL,
    request_hash    bytea NOT NULL,
    payment_id      uuid NOT NULL REFERENCES payment (id) DEFERRABLE INITIALLY DEFERRED,
    response_status integer,
    response_body   text,
    created_at      timestamptz NOT NULL,
    PRIMARY KEY (merchant_id, key)
);

GRANT SELECT, INSERT ON merchant, payment_transition TO payments_app;
GRANT SELECT, INSERT, UPDATE ON payment, provider_operation, idempotency_key TO payments_app;
