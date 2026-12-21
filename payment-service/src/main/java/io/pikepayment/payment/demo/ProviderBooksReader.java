package io.pikepayment.payment.demo;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reads the provider's own books, so that the demo can put them next to ours. */
public interface ProviderBooksReader {

    /** One line of the provider's books. */
    record Movement(String type, boolean approved, String declineCode, long amount, String currency, Instant processedAt) {
    }

    /** @return empty if the provider did not answer */
    Optional<List<Movement>> movementsOf(UUID paymentId);
}
