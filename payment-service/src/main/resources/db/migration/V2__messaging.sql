-- Messages to send. Written in the transaction of the change they announce, deleted after the broker confirmed them.
CREATE TABLE outbox (
    seq         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id          uuid NOT NULL UNIQUE,
    exchange    text NOT NULL,
    routing_key text NOT NULL,
    payload     bytea NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- Messages already processed. Written in the transaction of their effect.
CREATE TABLE inbox (
    message_id  uuid PRIMARY KEY,
    received_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX inbox_received_idx ON inbox (received_at);

GRANT SELECT, INSERT, DELETE, UPDATE ON outbox TO payments_app;
GRANT SELECT, INSERT, DELETE ON inbox TO payments_app;
