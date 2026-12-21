package io.pikepayment.payment.domain;

import java.time.Instant;
import java.util.UUID;

/** What we know about one provider operation. */
public sealed interface Outcome {

    record Approved(UUID transactionId, Instant processedAt) implements Outcome {
    }

    record Declined(UUID transactionId, String code, Instant processedAt) implements Outcome {
    }

    /** Anything may have happened, including success. */
    record Unknown(String reason) implements Outcome {
    }

    /** Not processed, and the provider can no longer process it. */
    record NeverProcessed() implements Outcome {
    }

    /** Still unknown after the longest time we are willing to wait. */
    record GaveUp() implements Outcome {
    }
}
