package io.pikepayment.payment.domain;

import static io.pikepayment.payment.domain.RefundStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RefundFlowTest {

    private static final Outcome APPROVED = new Outcome.Approved(UUID.randomUUID(), Instant.now());
    private static final Outcome REFUSED = new Outcome.Declined(UUID.randomUUID(), "no", Instant.now());
    private static final Outcome UNKNOWN = new Outcome.Unknown("timeout");
    private static final Outcome NEVER = new Outcome.NeverProcessed();
    private static final Outcome GAVE_UP = new Outcome.GaveUp();

    @Test
    void everyOutcomeHasOneDecision() {
        assertThat(RefundFlow.decide(APPROVED, 1)).isEqualTo(new RefundFlow.Decision(REFUNDED, false, null));
        assertThat(RefundFlow.decide(REFUSED, 1)).isEqualTo(new RefundFlow.Decision(FAILED, false, "no"));
        assertThat(RefundFlow.decide(UNKNOWN, 1)).isEqualTo(new RefundFlow.Decision(REFUND_UNKNOWN, false, "timeout"));
        assertThat(RefundFlow.decide(GAVE_UP, 1)).isEqualTo(new RefundFlow.Decision(MANUAL_REVIEW, false, "no_answer_from_provider"));
        assertThat(RefundFlow.decide(NEVER, 2)).isEqualTo(new RefundFlow.Decision(REFUNDING, true, "sent_again"));
        assertThat(RefundFlow.decide(NEVER, 3)).isEqualTo(new RefundFlow.Decision(MANUAL_REVIEW, false, "too_many_attempts"));
    }

    @Test
    void everyDecisionIsALegalTransition() {
        for (Outcome outcome : List.of(APPROVED, REFUSED, UNKNOWN, NEVER, GAVE_UP)) {
            for (RefundStatus from : List.of(REFUNDING, REFUND_UNKNOWN)) {
                RefundStatus target = RefundFlow.decide(outcome, 1).next();
                assertThat(from == target || from.canMoveTo(target)).as("%s after %s", outcome, from).isTrue();
            }
        }
    }

    @Test
    void finalStatesAreFinal() {
        assertThat(List.of(REJECTED, COMPLETED, FAILED)).allMatch(s -> s.next().isEmpty());
        assertThat(RESERVING.next()).containsExactlyInAnyOrder(REFUNDING, REJECTED);
        assertThat(REFUNDED.next()).containsExactly(COMPLETED);
        assertThat(RESERVING.canMoveTo(COMPLETED)).isFalse();
    }
}
