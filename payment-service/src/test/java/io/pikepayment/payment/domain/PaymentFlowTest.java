package io.pikepayment.payment.domain;

import static io.pikepayment.payment.domain.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PaymentFlowTest {

    private static final Outcome APPROVED = new Outcome.Approved(UUID.randomUUID(), Instant.now());
    private static final Outcome REFUSED = new Outcome.Declined(UUID.randomUUID(), "no", Instant.now());
    private static final Outcome UNKNOWN = new Outcome.Unknown("timeout");
    private static final Outcome NEVER = new Outcome.NeverProcessed();

    @Test
    void authorize() {
        assertThat(decide(OperationType.AUTHORIZE, APPROVED, true, 1)).isEqualTo(decision(AUTHORIZED, OperationType.CAPTURE, null));
        assertThat(decide(OperationType.AUTHORIZE, APPROVED, false, 1)).isEqualTo(decision(AUTHORIZED, null, null));
        assertThat(decide(OperationType.AUTHORIZE, REFUSED, true, 1)).isEqualTo(decision(DECLINED, null, "no"));
        assertThat(decide(OperationType.AUTHORIZE, UNKNOWN, true, 1)).isEqualTo(decision(AUTHORIZATION_UNKNOWN, null, "timeout"));
    }

    @Test
    void anAuthorizationIsNeverSentAgain() {
        assertThat(decide(OperationType.AUTHORIZE, NEVER, true, 1)).isEqualTo(decision(FAILED, null, "never_processed"));
    }

    @Test
    void aDeclinedCaptureReleasesTheHoldOnTheCard() {
        assertThat(decide(OperationType.CAPTURE, REFUSED, true, 1)).isEqualTo(decision(VOIDING, OperationType.VOID, "capture_declined:no"));
    }

    @Test
    void captureAndVoid() {
        assertThat(decide(OperationType.CAPTURE, APPROVED, true, 1)).isEqualTo(decision(CAPTURED, null, null));
        assertThat(decide(OperationType.CAPTURE, UNKNOWN, true, 1)).isEqualTo(decision(CAPTURE_UNKNOWN, null, "timeout"));
        assertThat(decide(OperationType.VOID, APPROVED, true, 1)).isEqualTo(decision(VOIDED, null, null));
        assertThat(decide(OperationType.VOID, UNKNOWN, true, 1)).isEqualTo(decision(VOID_UNKNOWN, null, "timeout"));
        assertThat(decide(OperationType.VOID, REFUSED, true, 1)).isEqualTo(decision(MANUAL_REVIEW, null, "void_declined:no"));
    }

    @Test
    void captureAndVoidAreSentAgainOnlyWhenTheFirstCanNoLongerHappenAndOnlyThreeTimes() {
        for (OperationType type : List.of(OperationType.CAPTURE, OperationType.VOID)) {
            assertThat(decide(type, NEVER, true, 1)).isEqualTo(decision(type.running(), type, "sent_again"));
            assertThat(decide(type, NEVER, true, 2)).isEqualTo(decision(type.running(), type, "sent_again"));
            assertThat(decide(type, NEVER, true, 3)).isEqualTo(decision(MANUAL_REVIEW, null, "too_many_attempts"));
        }
    }

    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "REFUND")
    void givingUpAlwaysEndsWithAPerson(OperationType type) {
        assertThat(decide(type, new Outcome.GaveUp(), true, 1)).isEqualTo(decision(MANUAL_REVIEW, null, "no_answer_from_provider"));
    }

    /** The table and the state machine are written separately; they must agree for every combination. */
    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "REFUND")
    void everyDecisionIsALegalTransition(OperationType type) {
        for (Outcome outcome : List.of(APPROVED, REFUSED, UNKNOWN, NEVER, new Outcome.GaveUp())) {
            for (int attempt = 1; attempt <= 3; attempt++) {
                PaymentStatus target = decide(type, outcome, true, attempt).next();
                assertThat(type.running() == target || type.running().canMoveTo(target)).as("%s %s", type, outcome).isTrue();
                assertThat(type.unknown() == target || type.unknown().canMoveTo(target)).as("%s %s", type, outcome).isTrue();
            }
        }
    }

    @Test
    void finalStatesAreFinal() {
        assertThat(List.of(VOIDED, COMPLETED, DECLINED, FAILED)).allMatch(s -> s.next().isEmpty());
        assertThat(AUTHORIZING.canMoveTo(CAPTURED)).isFalse();
        assertThat(CAPTURED.canMoveTo(VOIDING)).isFalse();
        assertThat(CAPTURED.canMoveTo(COMPLETED)).isTrue();
        assertThat(AUTHORIZED.next()).containsExactlyInAnyOrder(CAPTURING, VOIDING);
        assertThat(PaymentStatus.values()).filteredOn(PaymentStatus::unknown)
                .containsExactlyInAnyOrder(AUTHORIZATION_UNKNOWN, CAPTURE_UNKNOWN, VOID_UNKNOWN);
    }

    private static PaymentFlow.Decision decide(OperationType type, Outcome outcome, boolean autoCapture, int attempt) {
        return PaymentFlow.decide(type, outcome, autoCapture, attempt);
    }

    private static PaymentFlow.Decision decision(PaymentStatus next, OperationType plan, String reason) {
        return new PaymentFlow.Decision(next, plan, reason);
    }
}
