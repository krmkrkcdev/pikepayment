package io.pikepayment.payment;

import static io.pikepayment.payment.domain.OperationType.REFUND;
import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.contracts.messages.v1.LedgerCommand;
import io.pikepayment.contracts.messages.v1.LedgerEvent;
import io.pikepayment.contracts.messages.v1.RefundPosted;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.ledger.LedgerClient;
import io.pikepayment.payment.store.Refund;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class RefundIT extends PaymentTest {

    @Test
    void aRefundReservesThenRefundsThenBooks() {
        UUID payment = completedPayment(10_000);
        UUID refund = idOf(refund(payment, "r", 4_000), 202);
        // 40 % of the commission of 275 goes back, so the merchant pays the rest.
        assertThat(ledger.reservations).containsExactly(new ScriptedLedger.Reservation(refund, 3_890));
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUNDING);

        deliverMessages();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUNDED);
        LedgerCommand command = commandsForTheLedger().getFirst();
        assertThat(command.getPostRefund().getAmount()).isEqualTo(4_000);
        assertThat(command.getPostRefund().getCommission()).isEqualTo(110);

        LedgerEvent posted = LedgerEvent.newBuilder().setRefundPosted(
                RefundPosted.newBuilder().setPaymentId(payment.toString()).setRefundId(refund.toString())).build();
        ledgerReports(posted);
        ledgerReports(posted);
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.COMPLETED);
        assertThat(http.get().uri("/v1/refunds/" + refund).header("Authorization", "Bearer " + apiKey)).hasStatusOk();
    }

    @Test
    void partialRefundsAddUpToExactlyThePaymentAndItsCommission() {
        UUID payment = completedPayment(10_000);
        List<UUID> ids = List.of(idOf(refund(payment, "1", 3_333), 202), idOf(refund(payment, "2", 3_333), 202),
                idOf(refund(payment, "3", 3_334), 202));
        assertThat(ids.stream().mapToLong(id -> refunds.find(id).orElseThrow().commissionReturned()).sum()).isEqualTo(275);
        assertThat(refund(payment, "4", 1)).hasStatus(409);
    }

    @Test
    void simultaneousRefundsNeverExceedThePayment() throws Exception {
        UUID payment = completedPayment(10_000);
        CyclicBarrier start = new CyclicBarrier(8);
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String key = "parallel-" + i;
            calls.add(() -> {
                start.await();
                return refund(payment, key, 6_000).getResponse().getStatus();
            });
        }
        List<Integer> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (Future<Integer> f : threads.invokeAll(calls)) {
                answers.add(f.get());
            }
        }
        assertThat(answers).containsOnlyOnce(202).filteredOn(s -> s == 409).hasSize(7);
    }

    @Test
    void withoutEnoughMoneyTheProviderIsNeverAsked() {
        UUID payment = completedPayment(10_000);
        ledger.answer = LedgerClient.Result.INSUFFICIENT_BALANCE;
        UUID refund = idOf(refund(payment, "r", 10_000), 202);
        deliverMessages();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REJECTED);
        assertThat(provider.sent(REFUND)).isZero();

        ledger.answer = LedgerClient.Result.DONE;
        assertThat(refund(payment, "again", 10_000)).hasStatus(202);
    }

    @Test
    void aReservationWithoutAnAnswerIsRepeatedWithTheSameId() {
        UUID payment = completedPayment(10_000);
        ledger.answer = LedgerClient.Result.NO_ANSWER;
        UUID refund = idOf(refund(payment, "r", 1_000), 202);
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.RESERVING);
        assertThat(recovery.reserveAgain()).isZero(); // too early

        ledger.answer = LedgerClient.Result.DONE;
        clock.advance(Duration.ofSeconds(6));
        recovery.reserveAgain();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUNDING);
        assertThat(ledger.reservations).hasSize(2).extracting(ScriptedLedger.Reservation::refundId).containsOnly(refund);
        deliverMessages();
        assertThat(provider.sent(REFUND)).isEqualTo(1);
    }

    @Test
    void aRefusedRefundGivesTheReservedMoneyBack() {
        UUID payment = completedPayment(10_000);
        provider.onSend = o -> new Outcome.Declined(UUID.randomUUID(), "card_closed", Instant.now());
        UUID refund = idOf(refund(payment, "r", 4_000), 202);
        deliverMessages();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.FAILED);
        assertThat(commandsForTheLedger()).singleElement()
                .satisfies(c -> assertThat(c.getReleaseRefund().getReserved()).isEqualTo(3_890));
        provider.onSend = provider::approve;
        assertThat(refund(payment, "again", 10_000)).hasStatus(202);
    }

    @Test
    void aLostRefundAnswerIsResolvedByAsking() {
        UUID payment = completedPayment(10_000);
        provider.onSend = o -> {
            provider.approve(o);
            return new Outcome.Unknown("timeout");
        };
        UUID refund = idOf(refund(payment, "r", 4_000), 202);
        deliverMessages();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUND_UNKNOWN);
        clock.advance(Duration.ofSeconds(2));
        recovery.resolveOverdue();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUNDED);
        assertThat(provider.sent(REFUND)).isEqualTo(1);
    }

    @Test
    void aRefundThatNeverArrivedIsSentAgainOnceTheFirstHasExpired() {
        UUID payment = completedPayment(10_000);
        provider.onSend = o -> new Outcome.Unknown("timeout");
        UUID refund = idOf(refund(payment, "r", 4_000), 202);
        deliverMessages();
        provider.onSend = provider::approve;
        clock.advance(Duration.ofSeconds(16));
        recovery.resolveOverdue();
        deliverMessages();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUNDED);
        assertThat(provider.sent(REFUND)).isEqualTo(2);
        assertThat(provider.last().attempt()).isEqualTo(2);
    }

    @Test
    void anUnansweredRefundGoesToAPersonAndCanBeAskedAgain() {
        UUID payment = completedPayment(10_000);
        provider.onSend = o -> {
            provider.approve(o);
            return new Outcome.Unknown("timeout");
        };
        UUID refund = idOf(refund(payment, "r", 4_000), 202);
        deliverMessages();
        provider.reachable = false;
        clock.advance(Duration.ofHours(25));
        recovery.resolveOverdue();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.MANUAL_REVIEW);
        provider.reachable = true;
        assertThat(http.post().uri("/admin/payments/" + payment + "/recheck").header("X-Admin-Token", "dev-admin-token")).hasStatusOk();
        recovery.resolveOverdue();
        assertThat(refundStatus(refund)).isEqualTo(RefundStatus.REFUNDED);
    }

    @Test
    void theSameKeyRefundsOnce() {
        UUID payment = completedPayment(10_000);
        MvcTestResult first = refund(payment, "r", 1_000);
        MvcTestResult second = refund(payment, "r", 1_000);
        assertThat(text(second)).isEqualTo(text(first));
        assertThat(refunds.ofPayment(payment)).hasSize(1);
        assertThat(refund(payment, "r", 2_000)).hasStatus(422);
    }

    @Test
    void onlyOwnAndCompletedPaymentsCanBeRefunded() {
        UUID authorized = idOf(create("key", body(10_000, "tok_ok", false)), 201);
        assertThat(refund(authorized, "r", 1_000)).hasStatus(409);
        UUID completed = completedPayment(10_000);
        assertThat(refund(completed, "r0", 0)).hasStatus(400);
        UUID refund = idOf(refund(completed, "r1", 100), 202);
        apiKey = createMerchant();
        assertThat(refund(completed, "r2", 1_000)).hasStatus(404);
        assertThat(http.get().uri("/v1/refunds/" + refund).header("Authorization", "Bearer " + apiKey)).hasStatus(404);
    }

    @Test
    void aPayoutUsesTheSameIdWhenItIsRepeated() {
        assertThat(payout("p", 500)).hasStatus(201);
        assertThat(payout("p", 500)).hasStatus(201);
        assertThat(ledger.payouts).hasSize(2);
        assertThat(ledger.payouts.stream().distinct()).hasSize(1);
        ledger.answer = LedgerClient.Result.INSUFFICIENT_BALANCE;
        assertThat(payout("q", 500)).hasStatus(409);
        ledger.answer = LedgerClient.Result.CONFLICT;
        assertThat(payout("p", 501)).hasStatus(422);
        ledger.answer = LedgerClient.Result.NO_ANSWER;
        assertThat(payout("p", 500)).hasStatus(503);
        assertThat(http.get().uri("/v1/balance").header("Authorization", "Bearer " + apiKey)).hasStatus(503);
    }

    private MvcTestResult refund(UUID payment, String key, long amount) {
        return http.post().uri("/v1/payments/" + payment + "/refunds").header("Authorization", "Bearer " + apiKey)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + "}").exchange();
    }

    private MvcTestResult payout(String key, long amount) {
        return http.post().uri("/v1/payouts").header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + ",\"currency\":\"TRY\"}").exchange();
    }

    private RefundStatus refundStatus(UUID id) {
        return refunds.find(id).map(Refund::status).orElseThrow();
    }
}
