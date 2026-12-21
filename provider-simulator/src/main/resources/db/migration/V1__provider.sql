-- operation_ref is deliberately NOT unique. This provider does not protect its callers from
-- sending the same operation twice: it would charge the card twice, and the audit would show it.
CREATE TABLE provider_transaction (
    id            uuid PRIMARY KEY,
    operation_ref uuid NOT NULL,
    -- What the money is for: the payment, or the refund. Two approved rows with the same
    -- type and business_ref mean that a customer was charged (or refunded) twice.
    business_ref  uuid NOT NULL,
    payment_ref   uuid NOT NULL,
    type          text NOT NULL,
    amount        bigint NOT NULL,
    currency      char(3) NOT NULL,
    card_token    text,
    approved      boolean NOT NULL,
    decline_code  text,
    processed_at  timestamptz NOT NULL
);
CREATE INDEX ON provider_transaction (operation_ref);
CREATE INDEX ON provider_transaction (payment_ref);
CREATE INDEX ON provider_transaction (processed_at);

GRANT SELECT, INSERT ON provider_transaction TO provider_app;
