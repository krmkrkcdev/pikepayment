package io.pikepayment.payment.demo;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.payment.demo.Checks.Check;
import io.pikepayment.payment.demo.Checks.Result;
import io.pikepayment.payment.demo.ProviderBooksReader.Movement;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.ledger.LedgerClient.Entry;
import io.pikepayment.payment.ledger.LedgerClient.Line;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.Refund;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChecksTest {

    private static final Instant NOW = Instant.now();
    private static final Entry CAPTURE = new Entry("capture:1", "CAPTURE", NOW, List.of(new Line("PROVIDER_RECEIVABLE", "D", 10_000, "TRY"),
            new Line("MERCHANT_PAYABLE", "C", 9_725, "TRY"), new Line("COMMISSION_REVENUE", "C", 275, "TRY")));

    @Test
    void aPaymentWhoseBooksAgreePassesEveryCheck() {
        List<Check> checks = Checks.of(payment(PaymentStatus.COMPLETED), List.of(), List.of(CAPTURE),
                List.of(moved("AUTHORIZE", true), moved("CAPTURE", true)), true);
        assertThat(checks).extracting(Check::result).containsOnly(Result.OK);
    }

    @Test
    void takingTheMoneyTwiceFails() {
        List<Check> checks = Checks.of(payment(PaymentStatus.COMPLETED), List.of(), List.of(CAPTURE),
                List.of(moved("CAPTURE", true), moved("CAPTURE", true)), false);
        assertThat(checks.getFirst().result()).isEqualTo(Result.FAILED);
    }

    @Test
    void booksThatDisagreeWhileThePaymentMovesAreWaitingAndFailOnlyOnceItHasStopped() {
        List<Movement> captured = List.of(moved("AUTHORIZE", true), moved("CAPTURE", true));
        assertThat(Checks.of(payment(PaymentStatus.CAPTURED), List.of(), List.of(), captured, false))
                .filteredOn(c -> c.name().startsWith("The ledger")).extracting(Check::result).containsExactly(Result.WAITING);
        assertThat(Checks.of(payment(PaymentStatus.VOIDED), List.of(), List.of(), captured, true))
                .extracting(Check::result).containsExactly(Result.OK, Result.OK, Result.FAILED, Result.FAILED);
    }

    @Test
    void anUnbalancedEntryFails() {
        Entry broken = new Entry("capture:2", "CAPTURE", NOW, List.of(new Line("PROVIDER_RECEIVABLE", "D", 100, "TRY"),
                new Line("MERCHANT_PAYABLE", "C", 99, "TRY")));
        assertThat(Checks.of(payment(PaymentStatus.COMPLETED), List.of(), List.of(broken), List.of(), true).get(1).result())
                .isEqualTo(Result.FAILED);
    }

    @Test
    void aRefundIsComparedWithTheProvidersRefund() {
        Refund refund = new Refund(UUID.randomUUID(), UUID.randomUUID(), 4_000, 110, RefundStatus.COMPLETED, null, NOW);
        Entry refunded = new Entry("refund:1", "REFUND", NOW, List.of(new Line("MERCHANT_PAYABLE", "D", 3_890, "TRY"),
                new Line("COMMISSION_REVENUE", "D", 110, "TRY"), new Line("PROVIDER_RECEIVABLE", "C", 4_000, "TRY")));
        List<Movement> provider = List.of(moved("CAPTURE", true), new Movement("REFUND", true, null, 4_000, "TRY", NOW));
        assertThat(Checks.of(payment(PaymentStatus.COMPLETED), List.of(refund), List.of(CAPTURE, refunded), provider, true))
                .extracting(Check::result).containsOnly(Result.OK);
    }

    @Test
    void aBookThatDoesNotAnswerIsUnknown() {
        assertThat(Checks.of(payment(PaymentStatus.COMPLETED), List.of(), null, null, true)).extracting(Check::result).containsOnly(Result.UNKNOWN);
    }

    @Test
    void aPaymentIsSettledWhenNothingWillMoveByItself() {
        assertThat(Checks.settled(payment(PaymentStatus.COMPLETED), List.of(), false)).isTrue();
        assertThat(Checks.settled(payment(PaymentStatus.MANUAL_REVIEW), List.of(), false)).isTrue();
        assertThat(Checks.settled(payment(PaymentStatus.CAPTURE_UNKNOWN), List.of(), false)).isFalse();
        assertThat(Checks.settled(payment(PaymentStatus.COMPLETED), List.of(), true)).isFalse();
        Refund moving = new Refund(UUID.randomUUID(), UUID.randomUUID(), 4_000, 110, RefundStatus.REFUNDING, null, NOW);
        assertThat(Checks.settled(payment(PaymentStatus.COMPLETED), List.of(moving), false)).isFalse();
    }

    private static Payment payment(PaymentStatus status) {
        return new Payment(UUID.randomUUID(), UUID.randomUUID(), 10_000, "TRY", 275, "tok_demo_card", true, status, null, 0, NOW);
    }

    private static Movement moved(String type, boolean approved) {
        return new Movement(type, approved, approved ? null : "do_not_honor", 10_000, "TRY", NOW);
    }
}
