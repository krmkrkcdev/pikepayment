# ADR 0011: Reconciliation loads in chunks and compares in one statement

**Status:** accepted

## Context
The provider sends a file of everything it moved on a day. It is the only independent check of our books, and the last line of defence if the provider breaks a promise (ADR 0004). A file may have a million lines, and a job that dies at line 900,000 should not start over.

## Decision
A Spring Batch job with three steps:

1. **Check.** Read the file once: header date, number of lines, SHA-256. Half a file would look like thousands of missing payments, so nothing is loaded before the trailer has been verified.
2. **Load** in chunks of 5,000 lines. The lines of a chunk and the position in the file are committed in one transaction, so a restart continues with the first missing line.
3. **Compare** with a single SQL statement. Looking up each line separately would cost a million round trips.

Further rules:
- **No line is skipped.** Spring Batch can tolerate bad lines. Here a bad line is money that nobody has looked at, so the job stops.
- **The provider's clock decides the day.** Its timestamp travels with the booking command and is stored in the entry. With our own clock, every payment around midnight would be a false alarm.
- **An advisory lock tells a running job from a dead one.** After a crash the job is still marked as running. PostgreSQL releases the lock together with the dead connection, so whoever gets the lock may take over.
- **A file that changed after it was partly loaded is refused.** A person has to look at it.

The operation id is the key on both sides. A customer charged twice through two different operations therefore appears as `MISSING_IN_LEDGER`.

## Measured
`SettlementIT` with `-Dsettlement.rows=1000000` on 20 December 2026, MacBook Pro M1 Pro, PostgreSQL 17 in Docker, service heap limited to 256 MB, file of 92 MB. Seven idle containers of another project were running. One run:

| | Check | Load | Compare |
|---|---|---|---|
| Undisturbed, 1 million entries in the ledger | 0.3 s | 8.4 s | 5.9 s |
| Killed after 215,000 lines, 2 million entries in the ledger | 0.3 s | 6.0 s for the other 784,999 lines | 17.4 s |

All 21 planted differences of five kinds were found in both runs, and nothing else was reported. The comparison became slower with the larger ledger; this has not been investigated.

## Consequences
- Differences are reported and never corrected automatically.
- A reconciled day is not compared again. A booking that arrives after the comparison leaves a difference that a person has to close.
- The tables of Spring Batch are part of our migrations, because the runtime user may not create tables.
