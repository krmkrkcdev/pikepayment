# ADR 0007: RabbitMQ between the services, not Kafka

**Status:** accepted

## Context
The author's other project, PikeRO, uses Kafka. The messages there are events: facts that several readers consume at their own pace and may want to read again. The messages here are mostly commands: "send this operation", "book this capture", "deliver this webhook". Each has one recipient, is done once, and is then of no further interest.

## Decision
RabbitMQ 4.4 with quorum queues. What the payment flow needs is part of the broker:

| Need | RabbitMQ | Kafka |
|---|---|---|
| Retry one failed message while the others go on | per-message acknowledgement | the partition waits, or the application builds retry topics |
| Growing pause between retries | quorum queue setting | built by the application |
| "Deliver in 30 minutes" | message header | built by the application |
| Set a poisoned message aside | dead letter exchange | built by the application |
| More consumers than partitions | yes | no |
| Read old messages again | no | yes |
| Very high throughput from a log | no | yes |

The last two rows are Kafka's strengths, and this system needs neither: the ledger is the permanent record, not the broker.

## Consequences
- Queues give no order. Nothing here relies on it: state machines ignore messages that come late, and bookings do not depend on each other.
- RabbitMQ also delivers at least once. Outbox and inbox are needed with either broker.
- The delayed delivery used for webhooks requires RabbitMQ 4.4.
- If analytics ever needs the history of events, a stream should be added next to the queues, not instead of them.
