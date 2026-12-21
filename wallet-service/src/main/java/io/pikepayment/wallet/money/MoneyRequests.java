package io.pikepayment.wallet.money;

import io.pikepayment.wallet.WalletProperties;
import io.pikepayment.wallet.account.Accounts;
import io.pikepayment.wallet.account.User;
import io.pikepayment.wallet.ledger.LedgerClient;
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
    private final Clock clock;
    private final WalletProperties properties;

    public MoneyRequests(RequestStore store, Accounts accounts, LedgerClient ledger, Clock clock, WalletProperties properties) {
        this.store = store;
        this.accounts = accounts;
        this.ledger = ledger;
        this.clock = clock;
        this.properties = properties;
    }

    public Answer transfer(User sender, String key, String toEmail, long amount, String note) {
        User receiver = accounts.byEmail(toEmail).orElseThrow(() -> new NotFoundException("nobody has this email"));
        if (receiver.id().equals(sender.id())) {
            throw new IllegalArgumentException("a transfer needs somebody else to receive it");
        }
        String fingerprint = String.join("|", "TRANSFER", receiver.id().toString(), Long.toString(amount), note == null ? "" : note);
        return submit(sender, key, MoneyRequest.Type.TRANSFER, receiver.id(), amount, note, fingerprint);
    }

    public MoneyRequest get(User user, UUID id) {
        return store.get(id).filter(r -> r.userId().equals(user.id()) || user.id().equals(r.counterpartyId()))
                .orElseThrow(() -> new NotFoundException("no such request"));
    }

    private Answer submit(User user, String key, MoneyRequest.Type type, UUID counterparty, long amount, String note, String fingerprint) {
        Instant now = clock.instant();
        MoneyRequest request = new MoneyRequest(UUID.randomUUID(), type, user.id(), counterparty, amount, properties.currency(), note,
                key, fingerprint, MoneyRequest.Status.PENDING, null, 1, now.plus(properties.retry().firstCheck()), now, now);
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
        LedgerClient.Result result = switch (r.type()) {
            case TRANSFER -> ledger.transfer(r.id(), r.userId(), r.counterpartyId(), r.currency(), r.amount());
            case TOP_UP, WITHDRAWAL -> throw new UnsupportedOperationException(r.type() + " is not supported yet");
        };
        switch (result) {
            case DONE -> store.finish(r.id(), MoneyRequest.Status.COMPLETED, null);
            case REFUSED -> store.finish(r.id(), MoneyRequest.Status.FAILED, "insufficient_balance");
            case NO_ANSWER -> {
                Instant next = clock.instant().plus(pause(r.attempts()));
                log.info("ledger did not answer for request {}, attempt {}; trying again at {}", r.id(), r.attempts(), next);
                store.retryAt(r.id(), next, "ledger_no_answer");
            }
        }
    }

    /** Doubles after every attempt, up to the maximum. */
    Duration pause(int attempts) {
        Duration first = properties.retry().firstCheck();
        Duration max = properties.retry().maxCheckInterval();
        Duration pause = first.multipliedBy(1L << Math.min(Math.max(attempts - 1, 0), 20));
        return pause.compareTo(max) > 0 ? max : pause;
    }
}
