package io.pikepayment.payment.domain;

import java.util.Set;

/** The payment state machine. A step whose result is not known has a state of its own. */
public enum PaymentStatus {
    AUTHORIZING, AUTHORIZATION_UNKNOWN, AUTHORIZED,
    CAPTURING, CAPTURE_UNKNOWN, CAPTURED,
    VOIDING, VOID_UNKNOWN, VOIDED,
    /** Captured and booked in the ledger. */
    COMPLETED,
    /** The provider said no. */
    DECLINED,
    /** The provider never processed the authorization. No money moved. */
    FAILED,
    /** Automation ran out of safe options; a person decides. */
    MANUAL_REVIEW;

    public Set<PaymentStatus> next() {
        return switch (this) {
            case AUTHORIZING -> Set.of(AUTHORIZED, DECLINED, FAILED, AUTHORIZATION_UNKNOWN, MANUAL_REVIEW);
            case AUTHORIZATION_UNKNOWN -> Set.of(AUTHORIZED, DECLINED, FAILED, MANUAL_REVIEW);
            case AUTHORIZED -> Set.of(CAPTURING, VOIDING);
            case CAPTURING -> Set.of(CAPTURED, VOIDING, CAPTURE_UNKNOWN, MANUAL_REVIEW);
            case CAPTURE_UNKNOWN -> Set.of(CAPTURED, VOIDING, CAPTURING, MANUAL_REVIEW);
            case CAPTURED -> Set.of(COMPLETED);
            case VOIDING -> Set.of(VOIDED, VOID_UNKNOWN, MANUAL_REVIEW);
            case VOID_UNKNOWN -> Set.of(VOIDED, VOIDING, MANUAL_REVIEW);
            case MANUAL_REVIEW -> Set.of(AUTHORIZED, DECLINED, FAILED, CAPTURED, CAPTURING, VOIDING, VOIDED);
            case VOIDED, COMPLETED, DECLINED, FAILED -> Set.of();
        };
    }

    public boolean canMoveTo(PaymentStatus target) {
        return next().contains(target);
    }

    public boolean unknown() {
        return this == AUTHORIZATION_UNKNOWN || this == CAPTURE_UNKNOWN || this == VOID_UNKNOWN;
    }
}
