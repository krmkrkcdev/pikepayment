# ADR 0009: gRPC where the answer is needed now, messages everywhere else

**Status:** accepted

## Context
A refund must not start if the merchant cannot pay for it. Only the ledger knows the balance, and the decision is needed before the next step.

## Decision
Three synchronous calls exist: reserve the money for a refund, record a payout, read a balance. Everything after the point of no return travels by message, because it has to happen and may happen later.

- **Reserve, do not ask.** "Is there enough money?" is outdated the moment it is answered. Two refunds could both hear "yes". The call moves the money to a reserve account, so the ledger decides and acts in one transaction.
- **Every call has a deadline** of one second. gRPC waits forever by default.
- **Every changing call is idempotent** by its id. After a missed deadline the caller repeats the call. This is exactly what must not be done with the payment provider, and the difference is only that the ledger recognises a repeated id.
- Status codes are part of the contract: `FAILED_PRECONDITION` (not enough money) is an answer, `UNAVAILABLE` and `DEADLINE_EXCEEDED` are not.

REST would have worked. gRPC was chosen because the contract is compiled on both sides together with the messages, and because deadlines and status codes are part of the protocol.

## Consequences
Refunds stay in `RESERVING` while the ledger is down. Payments are not affected: they only need the queue.
