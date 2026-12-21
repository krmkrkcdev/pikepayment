package io.pikepayment.payment.ledger;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Calls to the ledger whose answer is needed at once. */
public interface LedgerClient {

    enum Result {
        DONE, INSUFFICIENT_BALANCE, CONFLICT,
        /** No answer in time. The call may have taken effect; repeating it with the same id is safe. */
        NO_ANSWER
    }

    record Balance(long available, long reservedForRefunds) {
    }

    /** @param direction D or C */
    record Line(String account, String direction, long amount, String currency) {
    }

    record Entry(String reference, String kind, Instant createdAt, List<Line> lines) {
    }

    Result reserveRefund(UUID refundId, UUID paymentId, UUID merchantId, String currency, long amount);

    Result recordPayout(String payoutId, UUID merchantId, String currency, long amount);

    /** Empty if the ledger did not answer. */
    Optional<Balance> balance(UUID merchantId, String currency);

    /** The entries of a payment, oldest first. Empty if the ledger did not answer. */
    Optional<List<Entry>> entries(UUID paymentId);
}
