package io.pikepayment.payment.domain;

/** A request to the provider, with the payment states it belongs to. */
public enum OperationType {
    AUTHORIZE(PaymentStatus.AUTHORIZING, PaymentStatus.AUTHORIZATION_UNKNOWN),
    CAPTURE(PaymentStatus.CAPTURING, PaymentStatus.CAPTURE_UNKNOWN),
    VOID(PaymentStatus.VOIDING, PaymentStatus.VOID_UNKNOWN);

    private final PaymentStatus running;
    private final PaymentStatus unknown;

    OperationType(PaymentStatus running, PaymentStatus unknown) {
        this.running = running;
        this.unknown = unknown;
    }

    public PaymentStatus running() {
        return running;
    }

    public PaymentStatus unknown() {
        return unknown;
    }
}
