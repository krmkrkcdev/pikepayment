# ADR 0003: A balance may be spread over several rows

**Status:** accepted; the default is 16 rows, see the measurement

## Context
Every capture increases the same platform accounts and, for a popular merchant, the same merchant account. With one row per balance, all of these transactions queue for one lock.

## Decision
An account balance is the sum of N rows ("slots"). An increase picks one slot at random. A decrease of an account that must not go below zero locks all slots in order, adds them up, and only then decides. `ledger.balance-slots` sets N, so the effect can be measured with the same code.

## Measured
`HotAccountBenchmark` on 20 December 2026: 32 writers book captures for ever new merchants, so that only the platform accounts are shared. PostgreSQL 17 in Docker on a MacBook Pro M1 Pro. Seven containers of another project were running and nearly idle. Averages of three rounds of 10 seconds, in alternating order:

| Rows per balance | Captures per second | Median | 99th percentile |
|---|---|---|---|
| 1 | 733 | 29.6 ms | 213.8 ms |
| 4 | 1,927 | 8.9 ms | 108.4 ms |
| 16 | 2,786 | 9.0 ms | 45.4 ms |
| 64 | 3,155 | 8.9 ms | 25.6 ms |

With one row, a transaction holds the lock until its commit has reached the disk, so captures are written one after the other. Most of the gain is reached with 16 rows. 64 rows add 13 % and make every withdrawal lock four times as many rows, so 16 is the default.

## Alternatives
- **No stored balance**, sum the lines when needed: withdrawals get slower as history grows.
- **Optimistic locking**: under contention it turns waiting into retrying.
- **One writer thread per account**: fast, but needs routing and a recovery story of its own.

## Consequences
Decreases become more expensive with N. That fits payments, where captures far outnumber refunds and payouts.
