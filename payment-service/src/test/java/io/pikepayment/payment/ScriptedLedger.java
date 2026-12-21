package io.pikepayment.payment;

import io.pikepayment.payment.ledger.LedgerClient;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** A ledger whose answer is chosen by the test. */
class ScriptedLedger implements LedgerClient {

    record Reservation(UUID refundId, long amount) {
    }

    record Payout(String id, long amount) {
    }

    final List<Reservation> reservations = new CopyOnWriteArrayList<>();
    final List<Payout> payouts = new CopyOnWriteArrayList<>();
    volatile Result answer;
    volatile List<Entry> entries;

    ScriptedLedger() {
        reset();
    }

    void reset() {
        reservations.clear();
        payouts.clear();
        answer = Result.DONE;
        entries = List.of();
    }

    @Override
    public Result reserveRefund(UUID refundId, UUID paymentId, UUID merchantId, String currency, long amount) {
        reservations.add(new Reservation(refundId, amount));
        return answer;
    }

    @Override
    public Result recordPayout(String payoutId, UUID merchantId, String currency, long amount) {
        payouts.add(new Payout(payoutId, amount));
        return answer;
    }

    @Override
    public Optional<List<Entry>> entries(UUID paymentId) {
        return answer == Result.NO_ANSWER ? Optional.empty() : Optional.of(entries);
    }

    @Override
    public Optional<Balance> balance(UUID merchantId, String currency) {
        return answer == Result.NO_ANSWER ? Optional.empty() : Optional.of(new Balance(700, 300));
    }
}
