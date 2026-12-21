# PikePayment

[Türkçe](README.tr.md)

Fault-tolerant payment infrastructure in Java. One claim, and everything here serves it:

> Services may crash, messages may arrive twice, the payment provider may not answer, and still no money is lost and nobody is charged twice.

**This is a demonstration project on synthetic data.** It is not connected to any bank or payment provider, must not be given real card data, and does not claim PCI DSS compliance.

## Architecture

```mermaid
flowchart LR
    M([Merchant]) -->|REST, idempotency key| P
    subgraph P[payment-service]
        SM[state machine] --- PO[(payments DB<br/>outbox, inbox)]
    end
    P -->|HTTP, request valid for 10 s| S[provider-simulator<br/>fails on purpose]
    S -.->|late result| P
    P <-->|RabbitMQ: commands and events| L
    P -->|gRPC: reserve refund, balance, payout| L
    subgraph L[ledger-service]
        DE[double-entry ledger] --- LO[(ledger DB<br/>INSERT and SELECT only)]
        RJ[reconciliation job]
    end
    S -.->|daily settlement file| RJ
    P -->|signed webhooks| M
```

| Service | Owns |
|---|---|
| `payment-service` | Public API, payment and refund state machines, calls to the provider, webhooks |
| `ledger-service` | The only record of money. Balanced entries, enforced by PostgreSQL. Reconciliation |
| `provider-simulator` | Stands for the outside world: loses requests and answers, answers late or twice, and keeps its own books |
| `wallet-service` | An app built on top: people sign up, top up by card, send money to each other and withdraw. React screens. Holds no money itself |

Java 21, Spring Boot 4.2, PostgreSQL 17, RabbitMQ 4.4, gRPC, Spring Batch, OpenTelemetry. [Why RabbitMQ and not Kafka](docs/adr/0007-rabbitmq-not-kafka.md).

## How the claim is kept

| Danger | Answer | Decision |
|---|---|---|
| The provider's answer is lost | The payment enters an `UNKNOWN` state and the provider is asked. A request is never sent again: the provider would charge twice | [0004](docs/adr/0004-unknown-outcomes.md) |
| The client repeats a request | Idempotency key: same key and body give the first answer, a different body is refused, two at once run once | [0005](docs/adr/0005-idempotency-keys.md) |
| A service crashes between database and broker | Transactional outbox and inbox: at-least-once delivery, an effect that happens once. Not "exactly once" | [0008](docs/adr/0008-outbox-and-inbox.md) |
| A bug writes an unbalanced entry | Triggers in PostgreSQL refuse it; the service's user may only insert and read | [0002](docs/adr/0002-ledger-rules-in-the-database.md) |
| Both sides disagree anyway | The provider's settlement file is compared with the ledger every day | [0011](docs/adr/0011-reconciliation.md) |

## Evidence

All numbers come from one MacBook Pro M1 Pro (16 GB), with PostgreSQL in Docker and the load generator on the same machine. Seven nearly idle containers of another project were running. Read them as the difference between two options under the same conditions, not as server capacity.

| What | Result | Details |
|---|---|---|
| Network to the provider cut three times while 400 payments arrive, once together with a crash of the service | 0 cards authorized twice; our 270 authorizations equal the provider's 270; 140 payments resolved by asking the provider | [NetworkCutIT](system-tests/src/test/java/io/pikepayment/system/NetworkCutIT.java) |
| Chaos during 400 payments and 100 refunds: payment service killed three times and ledger three times with SIGKILL, RabbitMQ restarted, network to the provider and to the broker cut, while the provider loses and duplicates answers | 0 customers charged twice, 0 refunded twice, 0 payments left open; provider and ledger agree on all 242 captures and 96 refunds; ledger balanced. In one run, one payment waited for a person: the provider declined both the capture and the void that compensates it, so no money moved. The test checks that no such payment was captured | [CrashIT](system-tests/src/test/java/io/pikepayment/system/CrashIT.java) |
| Hot account: one balance row against 16 | 733 → 2,786 captures per second, p99 214 → 45 ms | [ADR 0003](docs/adr/0003-balance-slots.md) |
| Virtual threads against 200 platform threads, provider answering after 1 s, 400 requests per second | median 11.5 s → 1.05 s, 0 failed requests in both | [ADR 0012](docs/adr/0012-virtual-threads.md) |
| Reconciliation of a settlement file with 1,000,000 lines | 14.6 s; killed at line 215,000, the restart loads only the rest; all 21 planted differences found | [ADR 0011](docs/adr/0011-reconciliation.md) |
| Mutation testing of the domain rules (PIT) | 29 of 29 and 49 of 51 mutants killed | [guide 9](docs/tr/09-olcumler.md) |
| One payment traced across HTTP, gRPC and the outbox | the same trace id arrives from both services | [LedgerCallIT](system-tests/src/test/java/io/pikepayment/system/LedgerCallIT.java) |

### Not yet shown

Stated plainly, because a claim without a run is not evidence. The chaos test above ran once.

- **Kubernetes**: the [Helm chart and kind scripts](deploy) are written, including a script that replaces all pods under load and fails on a single lost request. They have not run on a cluster yet, so there is no number for lost requests.
- **Load test of the whole flow** with Gatling: the scenario exists, the measurement of the full saga does not.

## Run it

Docker and JDK 21 are required; Node.js too for the wallet screens.

```bash
./mvnw verify
```

```bash
./demo.sh
```

The demo starts everything and shows a normal payment, a repeated request, a lost answer, a refund and the merchant's balance.

### Watch one payment

```bash
./demo.sh --journey
```

Then open http://localhost:18081/demo. Pick what should go wrong (a lost answer, a lost request, late processing, a refused capture and four more), start a payment and watch it live. The page puts three separate books side by side: our state changes and calls to the provider, the double-entry ledger, and the provider's own records. Four checks compare them: charged at most once, every entry balanced, our record equal to the provider's, the ledger equal to the provider's. All eight scenarios ended with every check passing when they were run against the real services.

![The payment journey page after a lost answer and a refund](docs/images/journey.png)

The page and its endpoints exist only with `DEMO_ENABLED=true`, because they need no login. The `prod` profile refuses to start with it.

### Use the wallet

```bash
./demo.sh --wallet
```

Then open http://localhost:18084, sign up and top up with one of the test cards; each one makes the fake bank fail in another way. A top-up is a card payment to the wallet, which is a merchant of the payment service, so everything above protects it too. The balance is read from the ledger every time; the wallet service keeps no copy of it ([ADR 0014](docs/adr/0014-wallet-balances-live-in-the-ledger.md)). Every request gets its own id before anything is called, and every retry carries the same id, so a lost answer or a double click moves the money once.

Run against the real services, all six test cards ended as the guide describes, with the four checks of the journey page passing for each payment and the fake bank counting no duplicate charge. The link on a top-up opens the same payment on the journey page.

| Home | A top-up whose answer from the bank was lost |
|---|---|
| ![The wallet's home page](docs/images/wallet-home.jpg) | ![A completed top-up](docs/images/wallet-top-up.jpg) |

## Documentation

- [Architecture decisions](docs/adr), fourteen of them
- [Illustrated guide in Turkish](docs/tr/README.md): every technology used here, how it works and why it was chosen
- [The payment journey page](docs/tr/11-odeme-yolculugu.md) (in Turkish): what each part of the page shows
- [The wallet](docs/tr/12-cuzdan.md) (in Turkish): top-up, transfer and withdrawal flows, sessions, and what is left out
