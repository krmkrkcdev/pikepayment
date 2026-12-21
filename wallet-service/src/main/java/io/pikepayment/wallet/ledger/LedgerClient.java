package io.pikepayment.wallet.ledger;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The ledger holds every wallet's money. Calls that change something are idempotent by their id. */
public interface LedgerClient {

    enum Result {
        DONE,
        /** The wallet does not have the money, or no captured payment backs a top-up. */
        REFUSED,
        /** No answer: the call may or may not have taken effect. Calling again with the same id is safe. */
        NO_ANSWER
    }

    /** @param amount positive for money in, negative for money out */
    record Movement(String reference, String kind, Instant at, long amount, long balanceAfter) {
    }

    Result transfer(UUID transferId, UUID from, UUID to, String currency, long amount);

    /** Moves a captured card payment of the wallet merchant into the user's wallet. Once per payment. */
    Result creditTopUp(UUID paymentId, UUID walletMerchant, UUID user, String currency, long amount);

    Result withdraw(UUID withdrawalId, UUID user, String currency, long amount);

    Optional<Long> balance(UUID user, String currency);

    /** Newest first. */
    Optional<List<Movement>> history(UUID user, String currency, int limit);
}
