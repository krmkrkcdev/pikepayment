package io.pikepayment.payment.domain;

import static io.pikepayment.payment.domain.OperationType.CAPTURE;
import static io.pikepayment.payment.domain.OperationType.VOID;

/** The saga's decision table: given the outcome of a step, what is the next state and the next step? */
public final class PaymentFlow {

    public static final int MAX_ATTEMPTS = 3;

    /** @param plan the operation to send next, or null */
    public record Decision(PaymentStatus next, OperationType plan, String reason) {
    }

    private PaymentFlow() {
    }

    public static Decision decide(OperationType type, Outcome outcome, boolean autoCapture, int attempt) {
        if (type == OperationType.REFUND) {
            throw new IllegalArgumentException("refunds are decided by RefundFlow");
        }
        return switch (outcome) {
            case Outcome.Unknown u -> new Decision(type.unknown(), null, u.reason());
            case Outcome.GaveUp g -> new Decision(PaymentStatus.MANUAL_REVIEW, null, "no_answer_from_provider");
            case Outcome.Approved a -> switch (type) {
                case AUTHORIZE -> new Decision(PaymentStatus.AUTHORIZED, autoCapture ? CAPTURE : null, null);
                case CAPTURE -> new Decision(PaymentStatus.CAPTURED, null, null);
                case VOID -> new Decision(PaymentStatus.VOIDED, null, null);
                case REFUND -> throw new IllegalArgumentException();
            };
            case Outcome.Declined d -> switch (type) {
                case AUTHORIZE -> new Decision(PaymentStatus.DECLINED, null, d.code());
                // Compensation: the customer's money is still on hold, so release it.
                case CAPTURE -> new Decision(PaymentStatus.VOIDING, VOID, "capture_declined:" + d.code());
                case VOID -> new Decision(PaymentStatus.MANUAL_REVIEW, null, "void_declined:" + d.code());
                case REFUND -> throw new IllegalArgumentException();
            };
            case Outcome.NeverProcessed n -> {
                if (type == OperationType.AUTHORIZE) {
                    // Never sent again: the customer may already have left or paid in another way.
                    yield new Decision(PaymentStatus.FAILED, null, "never_processed");
                }
                // The merchant still wants this step, and the old request can no longer take effect.
                yield attempt < MAX_ATTEMPTS
                        ? new Decision(type.running(), type, "sent_again")
                        : new Decision(PaymentStatus.MANUAL_REVIEW, null, "too_many_attempts");
            }
        };
    }
}
