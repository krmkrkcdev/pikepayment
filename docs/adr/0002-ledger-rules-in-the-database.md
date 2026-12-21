# ADR 0002: The database enforces the ledger rules

**Status:** accepted

## Context
Application code changes often and has bugs. A ledger that is only as correct as today's code is not a ledger.

## Decision
PostgreSQL enforces what must always be true:

| Rule | Mechanism |
|---|---|
| Debits equal credits per currency, at least two lines | Constraint trigger, deferred to commit |
| A committed entry is closed | Trigger compares the entry's transaction id with the current one |
| No update, no delete | The application user has only `INSERT` and `SELECT`; a trigger also stops the owner |
| An event is booked once | Unique `reference`, plus a hash that detects the same reference with other content |
| A line uses the currency of its account | Composite foreign key |

Corrections are new entries with the sides swapped. Balances are derived data in a separate table that can be rebuilt from the lines.

## Alternatives
- **Rules in Java only.** Faster inserts, but one wrong query ruins the books silently.
- **JPA.** An append-only table with explicit locks gains nothing from dirty checking, and the SQL that matters would be hidden. All services use `JdbcTemplate`.

## Consequences
Triggers cost time on every insert. That cost is part of the load test, not an argument against the rule.
