# ADR 0003: A balance may be spread over several rows

**Status:** accepted as a mechanism; the default stays at one row until the load test decides

## Context
Every capture increases the same platform accounts and, for a popular merchant, the same merchant account. With one row per balance, all of these transactions queue for one lock.

## Decision
An account balance is the sum of N rows ("slots"). An increase picks one slot at random. A decrease of an account that must not go below zero locks all slots in order, adds them up, and only then decides. `ledger.balance-slots` sets N, so the effect can be measured with the same code.

## Alternatives
- **No stored balance**, sum the lines when needed: withdrawals get slower as history grows.
- **Optimistic locking**: under contention it turns waiting into retrying.
- **One writer thread per account**: fast, but needs routing and a recovery story of its own.

## Consequences
Decreases become more expensive with N. That fits payments, where captures far outnumber refunds and payouts.
