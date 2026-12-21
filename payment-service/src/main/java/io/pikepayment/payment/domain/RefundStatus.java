package io.pikepayment.payment.domain;

import java.util.Set;

public enum RefundStatus {
    /** Asking the ledger to set the money aside. */
    RESERVING,
    /** The merchant does not have enough money. The provider was never asked. */
    REJECTED,
    REFUNDING, REFUND_UNKNOWN,
    /** The customer has the money back; the ledger entry is on its way. */
    REFUNDED,
    COMPLETED,
    /** The provider refused; the reserved money goes back to the merchant. */
    FAILED,
    MANUAL_REVIEW;

    public Set<RefundStatus> next() {
        return switch (this) {
            case RESERVING -> Set.of(REFUNDING, REJECTED);
            case REFUNDING -> Set.of(REFUNDED, FAILED, REFUND_UNKNOWN, MANUAL_REVIEW);
            case REFUND_UNKNOWN -> Set.of(REFUNDED, FAILED, REFUNDING, MANUAL_REVIEW);
            case MANUAL_REVIEW -> Set.of(REFUNDED, FAILED, REFUNDING);
            case REFUNDED -> Set.of(COMPLETED);
            case REJECTED, COMPLETED, FAILED -> Set.of();
        };
    }

    public boolean canMoveTo(RefundStatus target) {
        return next().contains(target);
    }
}
