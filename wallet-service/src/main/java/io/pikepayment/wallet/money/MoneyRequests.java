package io.pikepayment.wallet.money;

import io.pikepayment.wallet.WalletProperties;
import io.pikepayment.wallet.account.Accounts;
import io.pikepayment.wallet.account.User;
import io.pikepayment.wallet.ledger.LedgerClient;
import io.pikepayment.wallet.payment.PaymentGateway;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Turns what a user asks for into ledger calls. The rule that keeps money from being moved twice: a request gets its
 * id once, when it is first stored, and every call to the ledger for it carries that id. A retry, a double click or a
 * second instance can therefore only repeat a call, never make a second transfer.
 */
@Service
public class MoneyRequests {

    private static final Logger log = LoggerFactory.getLogger(MoneyRequests.class);

    public static class KeyReusedException extends RuntimeException {
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    /** @param replayed true if the key had been seen before and this is the earlier request */
    public record Answer(MoneyRequest request, boolean replayed) {
    }

    private final RequestStore store;
    private final Accounts accounts;
    private final LedgerClient ledger;
    private final PaymentGateway payments;
    private final Clock clock;
    private final WalletProperties properties;

    public MoneyRequests(RequestStore store, Accounts accounts, LedgerClient ledger, PaymentGateway payments, Clock clock,
                         WalletProperties properties) {
        this.store = store;
        this.accounts = accounts;
        this.ledger = ledger;
        this.payments = payments;
        this.clock = clock;
        this.properties = properties;
    }

    public Answer transfer(User sender, String key, String toEmail, long amount, String note) {
        User receiver = accounts.byEmail(toEmail).orElseThrow(() -> new NotFoundException("nobody has this email"));
        if (receiver.id().equals(sender.id())) {
            throw new IllegalArgumentException("a transfer needs somebody else to receive it");
        }
        String fingerprint = String.join("|", "TRANSFER", receiver.id().toString(), Long.toString(amount), note == null ? "" : note);
        return submit(sender, key, MoneyRequest.Type.TRANSFER, receiver.id(), amount, note, null, fingerprint);
    }

    public Answer topUp(User user, String key, long amount, String cardToken) {
        return submit(user, key, MoneyRequest.Type.TOP_UP, null, amount, null, cardToken, String.join("|", "TOP_UP", Long.toString(amount), cardToken));
    }

    public Answer withdraw(User user, String key, long amount) {
        return submit(user, key, MoneyRequest.Type.WITHDRAWAL, null, amount, null, null, String.join("|", "WITHDRAWAL", Long.toString(amount)));
    }

    /**
     * A webhook said that a payment changed. It is only a hint to look now instead of at the next retry: what counts is
     * what the payment service answers when asked, so a forged or reordered webhook cannot move money.
     */
    public void paymentChanged(UUID paymentId) {
        store.byPayment(paymentId).filter(r -> r.status() == MoneyRequest.Status.PENDING).ifPresent(this::attempt);
    }

    public MoneyRequest get(User user, UUID id) {
        return store.get(id).filter(r -> r.userId().equals(user.id()) || user.id().equals(r.counterpartyId()))
                .orElseThrow(() -> new NotFoundException("no such request"));
    }

    private Answer submit(User user, String key, MoneyRequest.Type type, UUID counterparty, long amount, String note, String cardToken,
                          String fingerprint) {
        Instant now = clock.instant();
        MoneyRequest request = new MoneyRequest(UUID.randomUUID(), type, user.id(), counterparty, amount, properties.currency(), note,
                key, fingerprint, MoneyRequest.Status.PENDING, null, 1, now.plus(properties.retry().firstCheck()), now, now, cardToken, null);
        if (!store.insert(request)) {
            MoneyRequest earlier = store.byKey(user.id(), key).orElseThrow();
            if (!earlier.fingerprint().equals(fingerprint)) {
                throw new KeyReusedException();
            }
            return new Answer(earlier, true);
        }
        // Stored first, then sent: if we crash in between, the retry finds the request and sends it.
        attempt(request);
        return new Answer(store.get(request.id()).orElseThrow(), false);
    }

    /** One try. Safe to run any number of times for the same request, also from two instances at once. */
    void attempt(MoneyRequest r) {
        switch (r.type()) {
            case TRANSFER -> settle(r, ledger.transfer(r.id(), r.userId(), r.counterpartyId(), r.currency(), r.amount()));
            case WITHDRAWAL -> settle(r, ledger.withdraw(r.id(), r.userId(), r.currency(), r.amount()));
            case TOP_UP -> topUp(r);
        }
    }

    private void settle(MoneyRequest r, LedgerClient.Result result) {
        switch (result) {
            case DONE -> store.finish(r.id(), MoneyRequest.Status.COMPLETED, null);
            case REFUSED -> store.finish(r.id(), MoneyRequest.Status.FAILED, "insufficient_balance");
            case NO_ANSWER -> later(r, "ledger_no_answer");
        }
    }

    /**
     * A top-up has two steps, and each can be repeated: the card payment (same Idempotency-Key, same payment) and the
     * ledger entry (same payment id, same entry). The wallet is credited only when the payment service itself says the
     * payment is COMPLETED, which means captured and booked.
     */
    private void topUp(MoneyRequest r) {
        PaymentGateway.Reply reply = r.paymentId() == null
                ? payments.start("wallet-top-up-" + r.id(), r.amount(), r.currency(), r.cardToken())
                : payments.get(r.paymentId());
        switch (reply) {
            case PaymentGateway.NoAnswer n -> later(r, "payment_no_answer");
            case PaymentGateway.Refused refused -> store.finish(r.id(), MoneyRequest.Status.FAILED, "payment_refused");
            case PaymentGateway.Known known -> {
                PaymentGateway.Payment payment = known.payment();
                if (r.paymentId() == null) {
                    store.setPayment(r.id(), payment.id());
                }
                switch (payment.status()) {
                    case "COMPLETED" -> {
                        LedgerClient.Result credited = ledger.creditTopUp(payment.id(), walletMerchant(), r.userId(), r.currency(), r.amount());
                        // REFUSED here would mean the capture is not booked; COMPLETED says it is, so only time can help.
                        if (credited == LedgerClient.Result.DONE) {
                            store.finish(r.id(), MoneyRequest.Status.COMPLETED, null);
                        } else {
                            later(r, credited == LedgerClient.Result.REFUSED ? "capture_not_booked" : "ledger_no_answer");
                        }
                    }
                    case "DECLINED" -> store.finish(r.id(), MoneyRequest.Status.FAILED, "card_declined");
                    case "FAILED" -> store.finish(r.id(), MoneyRequest.Status.FAILED, "payment_failed");
                    // The capture was refused and the hold on the card was released: no money moved.
                    case "VOIDED" -> store.finish(r.id(), MoneyRequest.Status.FAILED, "payment_voided");
                    case "MANUAL_REVIEW" -> later(r, "payment_in_review");
                    default -> later(r, "payment_in_progress");
                }
            }
        }
    }

    private void later(MoneyRequest r, String reason) {
        Instant next = clock.instant().plus(pause(r.attempts()));
        log.info("request {} not decided ({}), attempt {}; trying again at {}", r.id(), reason, r.attempts(), next);
        store.retryAt(r.id(), next, reason);
    }

    private UUID walletMerchant() {
        return UUID.fromString(properties.payment().merchantId());
    }

    /** Doubles after every attempt, up to the maximum. */
    Duration pause(int attempts) {
        Duration first = properties.retry().firstCheck();
        Duration max = properties.retry().maxCheckInterval();
        Duration pause = first.multipliedBy(1L << Math.min(Math.max(attempts - 1, 0), 20));
        return pause.compareTo(max) > 0 ? max : pause;
    }
}
