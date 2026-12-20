package io.pikepayment.payment.domain;

/** The decision table for the provider step of a refund. Same rules as {@link PaymentFlow}, other states. */
public final class RefundFlow {

    /** @param sendAgain whether a new operation has to be sent */
    public record Decision(RefundStatus next, boolean sendAgain, String reason) {
    }

    private RefundFlow() {
    }

    public static Decision decide(Outcome outcome, int attempt) {
        return switch (outcome) {
            case Outcome.Approved a -> new Decision(RefundStatus.REFUNDED, false, null);
            case Outcome.Declined d -> new Decision(RefundStatus.FAILED, false, d.code());
            case Outcome.Unknown u -> new Decision(RefundStatus.REFUND_UNKNOWN, false, u.reason());
            case Outcome.GaveUp g -> new Decision(RefundStatus.MANUAL_REVIEW, false, "no_answer_from_provider");
            case Outcome.NeverProcessed n -> attempt < PaymentFlow.MAX_ATTEMPTS
                    ? new Decision(RefundStatus.REFUNDING, true, "sent_again")
                    : new Decision(RefundStatus.MANUAL_REVIEW, false, "too_many_attempts");
        };
    }
}
