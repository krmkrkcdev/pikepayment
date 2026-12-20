# PikePayment

Fault-tolerant payment infrastructure in Java. One claim, and everything here serves it:

> Services may crash, messages may arrive twice, the payment provider may not answer, and still no money is lost and nobody is charged twice.

**This is a demonstration project on synthetic data.** It is not connected to any bank or payment provider, must not be given real card data, and does not claim PCI DSS compliance.

## Status

| Part | State |
|---|---|
| Double-entry ledger with rules enforced by PostgreSQL | done |
| Payment flow, idempotency, resolution of unknown outcomes | done |
| RabbitMQ saga, gRPC, refunds, webhooks, reconciliation, Kubernetes | planned |

## Run the tests

Docker and JDK 21 are required.

```bash
./mvnw verify
```

This includes [CrashIT](system-tests/src/test/java/io/pikepayment/system/CrashIT.java), which kills the payment service while it is taking payments and then compares its books with the provider's.

## Documentation

- [Architecture decisions](docs/adr)
- [Illustrated guide in Turkish](docs/tr/README.md)
