# ADR 0008: Transactional outbox and inbox

**Status:** accepted

## Context
A database and a broker cannot commit together. If a service commits and then crashes before publishing, the message is lost. If it publishes first and then rolls back, the message speaks of something that never happened.

## Decision
- **Outbox:** the message is a row, written in the transaction that makes it true. A relay publishes the rows, waits for the broker's confirmation and only then deletes them. Several instances share the work through `FOR UPDATE SKIP LOCKED`.
- **Inbox:** the consumer stores the message id in the transaction that applies the message. A second delivery meets the primary key and changes nothing.
- The consumer acknowledges after its commit.

This is at-least-once delivery with an effect that happens once. It is **not** exactly-once delivery, which nobody can offer across a network.

Commands that call the provider do not use the inbox. Their guard is the state of the operation row, which must be committed *before* the call (ADR 0004).

## Consequences
- Polling adds a small delay to every message.
- Both services contain their own copy of the outbox classes. Only the message contracts are shared. A shared library would save about 200 lines and would tie the releases of the two services together.
- Inbox rows are deleted after seven days, far longer than a message can wait in a queue before it is dead-lettered.
