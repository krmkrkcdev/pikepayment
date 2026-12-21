package io.pikepayment.wallet;

import io.pikepayment.wallet.payment.PaymentGateway;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** The payment service of a test: idempotent by key like the real one, and it can lose its answer on purpose. */
public class FakePayments implements PaymentGateway {

    public enum Mode {
        ANSWER,
        /** The payment is created, but the answer is lost. */
        LOSE_ANSWER,
        DOWN
    }

    public record Started(UUID id, long amount, String cardToken) {
    }

    public volatile Mode mode = Mode.ANSWER;
    private final Map<String, Started> byKey = new HashMap<>();
    private final Map<UUID, String> status = new HashMap<>();
    public int starts;

    public synchronized void reset() {
        mode = Mode.ANSWER;
        byKey.clear();
        status.clear();
        starts = 0;
    }

    public synchronized int payments() {
        return byKey.size();
    }

    public synchronized Started only() {
        if (byKey.size() != 1) {
            throw new AssertionError("expected one payment, found " + byKey.size());
        }
        return byKey.values().iterator().next();
    }

    public synchronized void set(UUID paymentId, String newStatus) {
        status.put(paymentId, newStatus);
    }

    @Override
    public synchronized Reply start(String idempotencyKey, long amount, String currency, String cardToken) {
        starts++;
        if (mode == Mode.DOWN) {
            return new NoAnswer();
        }
        Started payment = byKey.computeIfAbsent(idempotencyKey, key -> new Started(UUID.randomUUID(), amount, cardToken));
        status.putIfAbsent(payment.id(), "AUTHORIZING");
        return mode == Mode.LOSE_ANSWER ? new NoAnswer() : new Known(new Payment(payment.id(), status.get(payment.id()), null));
    }

    @Override
    public synchronized Reply get(UUID paymentId) {
        if (mode == Mode.DOWN) {
            return new NoAnswer();
        }
        return new Known(new Payment(paymentId, status.get(paymentId), null));
    }
}
