# ADR 0005: The idempotency key is stored with the payment

**Status:** accepted

## Decision
`POST /v1/payments` requires an `Idempotency-Key`. The key and the payment are inserted in one transaction.

- Same key, same meaning: the first answer, word for word.
- Same key, other content: `422`.
- The first request is still running, or its process died: `202` with the current state of the same payment.

The content is compared by meaning (amount, currency, card token, capture mode), not by bytes.

## Why not a lock with a timeout
A lock that survives a crash blocks the customer; a lock that expires lets a second charge through. Because the key cannot exist without its payment, neither can happen here.
