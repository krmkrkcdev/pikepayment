# ADR 0010: Webhooks are signed, repeated, and kept out of our own network

**Status:** accepted

## Decision
**Signature.** `PikePayment-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of "t.body">`. The timestamp is signed too, so a recorded request cannot be replayed later. The secret is encrypted with AES-256-GCM and not hashed, because we have to read it to sign.

**Repetition.** Eight attempts, with pauses of 10 s, 1 min, 5 min, 30 min, 2 h, 6 h and 12 h. The broker does the waiting. Afterwards the event is `EXHAUSTED` and can be sent again by hand. Events may arrive twice or out of order, so each has an id, and merchants should read the current state before acting.

**SSRF.** The merchant chooses the address, so without protection anybody could use us to call our database or the metadata service of the cloud.
- Only `https`, no credentials in the address, no redirects.
- The check for internal addresses happens during name resolution, and the connection uses the addresses that were checked. Checking first and resolving again later would allow DNS rebinding: a name that is public for the check and internal for the connection.
- IPv6 is an allow list (global unicast), because internal IPv4 addresses can be written as IPv6 in several ways.

**Isolation.** Webhooks have their own queue and threads. A merchant that answers slowly delays other webhooks, but never a payment.

## Consequences
A network policy that forbids the service to reach internal addresses is still advisable. It protects even if this code is wrong.
