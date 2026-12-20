CREATE TABLE refund (
    id                  uuid PRIMARY KEY,
    payment_id          uuid NOT NULL REFERENCES payment (id),
    amount              bigint NOT NULL CHECK (amount > 0),
    commission_returned bigint NOT NULL CHECK (commission_returned BETWEEN 0 AND amount),
    status              text NOT NULL,
    status_reason       text,
    -- While RESERVING: when to ask the ledger again if no answer has been recorded by then.
    next_attempt_at     timestamptz,
    created_at          timestamptz NOT NULL,
    updated_at          timestamptz NOT NULL
);
CREATE INDEX refund_payment_idx ON refund (payment_id);
CREATE INDEX refund_reserving_idx ON refund (next_attempt_at) WHERE status = 'RESERVING';

ALTER TABLE provider_operation ADD COLUMN refund_id uuid REFERENCES refund (id);
ALTER TABLE provider_operation DROP CONSTRAINT provider_operation_payment_id_type_attempt_key;
CREATE UNIQUE INDEX provider_operation_attempt_key ON provider_operation (payment_id, type, refund_id, attempt) NULLS NOT DISTINCT;

-- A key now belongs to a payment or to a refund.
ALTER TABLE idempotency_key DROP CONSTRAINT idempotency_key_payment_id_fkey;
ALTER TABLE idempotency_key RENAME COLUMN payment_id TO resource_id;

ALTER TABLE outbox ADD COLUMN deliver_at timestamptz;

-- The secret has to be readable to sign with it, so it is encrypted and not hashed.
ALTER TABLE merchant ADD COLUMN webhook_url text, ADD COLUMN webhook_secret bytea;

CREATE TABLE webhook_event (
    id           uuid PRIMARY KEY,
    merchant_id  uuid NOT NULL REFERENCES merchant (id),
    type         text NOT NULL,
    body         text NOT NULL,
    status       text NOT NULL DEFAULT 'PENDING',
    attempts     integer NOT NULL DEFAULT 0,
    last_result  text,
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX webhook_event_merchant_idx ON webhook_event (merchant_id, created_at DESC);

GRANT SELECT, INSERT, UPDATE ON refund, webhook_event TO payments_app;
