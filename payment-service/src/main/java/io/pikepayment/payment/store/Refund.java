package io.pikepayment.payment.store;

import io.pikepayment.payment.domain.RefundStatus;
import java.time.Instant;
import java.util.UUID;

public record Refund(UUID id, UUID paymentId, long amount, long commissionReturned, RefundStatus status, String statusReason,
                     Instant createdAt) {

    /** What the merchant pays; the rest is commission that we give back. */
    public long merchantShare() {
        return amount - commissionReturned;
    }
}
