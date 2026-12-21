# ADR 0014: A wallet's balance lives only in the ledger

**Status:** accepted

## Context
The wallet adds people: they sign up, top up by card, send money to each other and withdraw. The wallet service needs
to show a balance, refuse a transfer without the money behind it, and survive the same failures as the rest: a lost
answer from the payment service or the ledger, a webhook that comes twice or never, a double click.

## Decision
- The wallet service keeps **no balance column**. A wallet is an account in the ledger (`WALLET`, owned by one user),
  and the ledger refuses an entry that would take it below zero, with the same locking that protects merchants.
- Every request to move money is stored first with its own id, and every call for it carries that id: a transfer is
  `transfer:<id>` in the ledger, a top-up uses `wallet-top-up-<id>` as its Idempotency-Key at the payment service and
  `top-up:<payment id>` in the ledger. A retry can therefore only repeat a call.
- A top-up is a card payment to the wallet merchant. The wallet is credited only when the payment service says
  `COMPLETED`, and the ledger checks that the captures of that payment credited the wallet merchant with at least the
  amount. A caller cannot create money by saying a payment was paid.
- Webhooks from the payment service are signed and only make the wallet look now; a retry loop asks the payment service
  for every top-up that is still open, so a lost webhook only delays the money.

## Why not a balance in the wallet's own database
Two records of the same money disagree sooner or later: a crash between the two writes, a retry that updates one of
them twice. Keeping the money in one place means there is nothing to reconcile between the wallet and the ledger.
The price is that the balance cannot be shown while the ledger does not answer; the screens then say so instead of
showing zero.

## Why the wallet merchant pays no commission
A top-up of 100 TRY must put 100 TRY into the wallet, and the ledger refuses a top-up larger than what the capture
credited to the merchant. Fees for top-ups would be a business decision; here they would only blur the example.
