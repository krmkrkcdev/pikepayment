package io.pikepayment.payment.ledger;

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

    Result reserveRefund(UUID refundId, UUID paymentId, UUID merchantId, String currency, long amount);

    Result recordPayout(String payoutId, UUID merchantId, String currency, long amount);

    /** Empty if the ledger did not answer. */
    Optional<Balance> balance(UUID merchantId, String currency);
}
