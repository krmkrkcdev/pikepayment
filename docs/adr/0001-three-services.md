# ADR 0001: Three services, one database each

**Status:** accepted

## Context
The project has to show that money is neither lost nor charged twice when parts fail independently. That needs a real process boundary between "talks to the outside" and "owns the money records".

## Decision
- `payment-service`: public API, payment state machine, provider calls.
- `ledger-service`: the only owner of money records.
- `provider-simulator`: stands for the outside world and keeps its own books.

Each service has its own database and its own database users. They share contracts only, never tables.

## Alternatives
- **Modular monolith.** Simpler, and the right default for most products. Here it would remove the failure mode that the project is about.
- **More services** (webhooks, merchants, reconciliation). Each adds deployment and failure modes without a new lesson.

## Consequences
A payment and its ledger entry cannot share a transaction. They are connected by messages that may arrive twice or late, and both sides have to cope with that.
