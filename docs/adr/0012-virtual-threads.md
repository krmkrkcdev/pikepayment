# ADR 0012: Virtual threads

**Status:** accepted

## Context
Authorizing a payment means waiting for the provider, often for a second or more. With the classic model each waiting request occupies one of Tomcat's 200 threads. Reactive code avoids that, at the price of code that is harder to read and to debug.

## Decision
Virtual threads for requests, message listeners and scheduled jobs. The code stays sequential.

## Measured
`ThreadsBenchmark` on 20 December 2026: the same service and the same load, only `spring.threads.virtual.enabled` differs. The provider answers after 1 second. Gatling sends requests at a fixed rate for 20 seconds. Load generator, services and database share one MacBook Pro M1 Pro, so the absolute numbers are no statement about a server. Two rounds, both shown:

| Requests per second | Threads | Median | 99th percentile | Failed |
|---|---|---|---|---|
| 150 | platform | 1.01 / 1.01 s | 1.31 / 1.19 s | 0 |
| 150 | virtual | 1.02 / 1.01 s | 1.60 / 1.08 s | 0 |
| 400 | platform | 11.5 / 11.5 s | 23.6 / 22.3 s | 0 |
| 400 | virtual | 1.04 / 1.05 s | 2.05 / 4.12 s | 0 |

Below the limit there is no difference. 200 threads that each wait one second can serve at most 200 requests per second, and the surplus queues up. The flight recordings show up to 278 platform threads in the classic service and up to 84 with virtual threads. No virtual thread was reported as pinned.

## Consequences
- Virtual threads do not make anything faster. They only make waiting cheap.
- The pool of threads no longer protects what lies behind it. The limit is now the pool of database connections, so no transaction may stay open during a call to the provider. This is the rule of ADR 0004 anyway.
