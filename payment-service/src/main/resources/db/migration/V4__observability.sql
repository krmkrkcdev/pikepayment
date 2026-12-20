-- The trace that a message belongs to. The relay runs later and in a thread of its own, so the trace has to be stored.
ALTER TABLE outbox ADD COLUMN traceparent text;

-- Keeps the counting of open questions cheap, however many payments there are.
CREATE INDEX payment_unresolved_idx ON payment (status)
    WHERE status IN ('AUTHORIZATION_UNKNOWN', 'CAPTURE_UNKNOWN', 'VOID_UNKNOWN', 'MANUAL_REVIEW');
CREATE INDEX refund_unresolved_idx ON refund (status) WHERE status IN ('REFUND_UNKNOWN', 'MANUAL_REVIEW');
