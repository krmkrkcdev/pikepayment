package io.pikepayment.payment.store;

import io.pikepayment.payment.domain.OperationType;
import java.time.Instant;
import java.util.UUID;

public record Operation(UUID id, UUID paymentId, UUID refundId, OperationType type, int attempt, long amount, String currency,
                        String cardToken, Status status, Instant validUntil, int checks, Instant giveUpAt) {

    public enum Status {
        /** Decided, not sent yet. */
        PLANNED,
        /** Sent, or about to be sent. Without an answer this means "unknown". */
        IN_FLIGHT,
        APPROVED, DECLINED, NOT_PROCESSED, GAVE_UP
    }
}
