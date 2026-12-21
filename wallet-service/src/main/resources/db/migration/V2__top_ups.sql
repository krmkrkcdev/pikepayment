-- A top-up is a card payment to the wallet merchant. Its id is known once the payment service has answered;
-- until then a retry asks again with the same Idempotency-Key and gets the same payment.
ALTER TABLE money_request ADD COLUMN card_token text;
ALTER TABLE money_request ADD COLUMN payment_id uuid UNIQUE;
ALTER TABLE money_request ADD CONSTRAINT top_up_has_card CHECK ((type = 'TOP_UP') = (card_token IS NOT NULL));
ALTER TABLE money_request ADD CONSTRAINT only_top_ups_have_payments CHECK (type = 'TOP_UP' OR payment_id IS NULL);

-- Webhooks already handled. A webhook may arrive twice; handling it again is harmless, this only saves the work.
CREATE TABLE webhook_event (
    event_id    uuid PRIMARY KEY,
    received_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON webhook_event TO wallet_app;
