package io.pikepayment.wallet.money;

import java.time.Instant;
import java.util.UUID;

/** A request to move money and what became of it. The money itself is in the ledger. */
public record MoneyRequest(UUID id, Type type, UUID userId, UUID counterpartyId, long amount, String currency, String note,
                           String idempotencyKey, String fingerprint, Status status, String reason, int attempts,
                           Instant nextAttemptAt, Instant createdAt, Instant updatedAt, String cardToken, UUID paymentId) {

    public enum Type {
        TRANSFER, TOP_UP, WITHDRAWAL
    }

    public enum Status {
        /** Not decided yet. Retried until it is; every retry is safe because the ledger knows the id. */
        PENDING,
        COMPLETED,
        FAILED
    }
}
