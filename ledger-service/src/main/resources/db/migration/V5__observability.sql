-- The trace that a message belongs to. The relay runs later and in a thread of its own, so the trace has to be stored.
ALTER TABLE outbox ADD COLUMN traceparent text;
