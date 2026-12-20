package io.pikepayment.payment;

import io.pikepayment.contracts.messages.v1.ExecuteOperation;
import io.pikepayment.contracts.messages.v1.LedgerCommand;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.contracts.messages.v1.PostRefund;
import io.pikepayment.contracts.messages.v1.ReleaseRefund;
import io.pikepayment.payment.domain.OperationType;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.domain.PaymentFlow;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.domain.RefundFlow;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.messaging.Outbox;
import io.pikepayment.payment.messaging.Topology;
import io.pikepayment.payment.provider.Provider;
import io.pikepayment.payment.store.Operation;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.store.Refund;
import io.pikepayment.payment.store.RefundStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends operations to the provider and applies their outcomes.
 *
 * <p>Three steps, and only the middle one is outside of a transaction: record the intent, call, record the outcome.
 * Wherever the process dies, the database still says that a request may have been sent.
 */
@Service
public class Operations {

    private static final Logger log = LoggerFactory.getLogger(Operations.class);

    private final PaymentStore store;
    private final RefundStore refunds;
    private final Outbox outbox;
    private final Announcements announcements;
    private final Provider provider;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final PaymentProperties properties;

    public Operations(PaymentStore store, RefundStore refunds, Outbox outbox, Announcements announcements, Provider provider,
                      TransactionTemplate transaction, Clock clock, PaymentProperties properties) {
        this.store = store;
        this.refunds = refunds;
        this.outbox = outbox;
        this.announcements = announcements;
        this.provider = provider;
        this.transaction = transaction;
        this.clock = clock;
        this.properties = properties;
    }

    /** Sends a planned operation. Calling this twice, even at the same time, sends it once. */
    public void execute(UUID operationId) {
        Instant now = clock.instant();
        Optional<Operation> started = transaction.execute(tx -> store.start(operationId,
                now.plus(properties.provider().requestValidity()),
                // If this process dies, recovery takes over once the call must have ended.
                now.plus(properties.provider().connectTimeout()).plus(properties.provider().readTimeout())
                        .plus(properties.recovery().firstCheck()),
                now.plus(properties.recovery().giveUpAfter())));
        started.ifPresent(operation -> settle(operationId, provider.send(operation)));
    }

    /** Asks the provider about an operation whose answer is overdue. */
    public void resolve(Operation operation) {
        // Taken before the question: an answer can only prove what was true when it was given.
        Instant askedAt = clock.instant();
        Outcome outcome = provider.find(operation.id()).orElseGet(() -> {
            // "Not found" is final only when the request has expired. Before that, it may still be on its way.
            boolean expired = askedAt.isAfter(operation.validUntil().plus(properties.provider().clockMargin()));
            return expired ? new Outcome.NeverProcessed() : new Outcome.Unknown("not_found_yet");
        });
        if (outcome instanceof Outcome.Unknown && askedAt.isAfter(operation.giveUpAt())) {
            outcome = new Outcome.GaveUp();
        }
        settle(operation.id(), outcome);
    }

    /**
     * Applies an outcome once. The direct answer, the recovery job and a provider callback may all arrive here for the
     * same operation, in any order; the first definite outcome wins and the others change nothing.
     */
    public void settle(UUID operationId, Outcome outcome) {
        transaction.executeWithoutResult(tx -> {
            UUID paymentId = store.paymentOf(operationId).orElse(null);
            if (paymentId == null) {
                log.warn("result for unknown operation {}", operationId);
                return;
            }
            Payment payment = store.lockPayment(paymentId);
            Operation operation = store.operation(operationId);
            boolean definite = !(outcome instanceof Outcome.Unknown || outcome instanceof Outcome.GaveUp);
            boolean open = operation.status() == Operation.Status.IN_FLIGHT
                    || operation.status() == Operation.Status.GAVE_UP && definite;
            if (!open) {
                warnIfContradicting(operation, outcome);
                return;
            }
            if (outcome instanceof Outcome.Unknown) {
                store.checkAgainAt(operationId, clock.instant().plus(delay(operation.checks())));
            } else {
                store.close(operationId, outcome);
            }
            if (operation.type() == OperationType.REFUND) {
                applyToRefund(payment, refunds.find(operation.refundId()).orElseThrow(), operation, outcome);
            } else {
                applyToPayment(payment, operation, outcome);
            }
        });
    }

    private void applyToPayment(Payment payment, Operation operation, Outcome outcome) {
        if (outcome instanceof Outcome.Unknown && payment.status() != operation.type().running()) {
            return; // already marked as unknown, or under manual review
        }
        PaymentFlow.Decision decision = PaymentFlow.decide(operation.type(), outcome, payment.autoCapture(), operation.attempt());
        if (decision.next() != payment.status()) {
            store.move(payment, decision.next(), decision.reason());
            announcements.payment(store.payment(payment.id()).orElseThrow());
        }
        if (decision.next() == PaymentStatus.CAPTURED) {
            // The money has moved, so there is no way back: the ledger entry is retried until it succeeds.
            outbox.add(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, LedgerCommand.newBuilder().setPostCapture(PostCapture.newBuilder()
                    .setOperationId(operation.id().toString()).setPaymentId(payment.id().toString())
                    .setMerchantId(payment.merchantId().toString()).setCurrency(payment.currency())
                    .setAmount(payment.amount()).setCommission(payment.commission()).setProcessedAt(processedAt(outcome))).build());
        }
        if (decision.plan() != null) {
            int attempt = decision.plan() == operation.type() ? operation.attempt() + 1 : 1;
            plan(store.lockPayment(payment.id()), decision.plan(), attempt, decision.reason());
        }
    }

    private void applyToRefund(Payment payment, Refund refund, Operation operation, Outcome outcome) {
        if (outcome instanceof Outcome.Unknown && refund.status() != RefundStatus.REFUNDING) {
            return; // already marked as unknown, or under manual review
        }
        RefundFlow.Decision decision = RefundFlow.decide(outcome, operation.attempt());
        if (decision.next() != refund.status()) {
            refunds.move(refund, decision.next(), decision.reason());
        }
        if (decision.sendAgain()) {
            planRefund(payment, refund, operation.attempt() + 1);
        }
        if (decision.next() == RefundStatus.REFUNDED) {
            outbox.add(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, LedgerCommand.newBuilder().setPostRefund(PostRefund.newBuilder()
                    .setRefundId(refund.id().toString()).setPaymentId(payment.id().toString())
                    .setMerchantId(payment.merchantId().toString()).setCurrency(payment.currency())
                    .setAmount(refund.amount()).setCommission(refund.commissionReturned()).setProcessedAt(processedAt(outcome))).build());
        }
        if (decision.next() == RefundStatus.FAILED) {
            announcements.refund(payment, refunds.find(refund.id()).orElseThrow());
            // Compensation: no money left the provider, so the merchant gets its reserved money back.
            if (refund.merchantShare() > 0) {
                outbox.add(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, LedgerCommand.newBuilder().setReleaseRefund(ReleaseRefund.newBuilder()
                        .setRefundId(refund.id().toString()).setPaymentId(payment.id().toString())
                        .setMerchantId(payment.merchantId().toString()).setCurrency(payment.currency())
                        .setReserved(refund.merchantShare())).build());
            }
        }
    }

    private static long processedAt(Outcome outcome) {
        return ((Outcome.Approved) outcome).processedAt().toEpochMilli();
    }

    /** Must run in the transaction that holds the lock on the payment. */
    void planRefund(Payment payment, Refund refund, int attempt) {
        send(store.planOperation(payment.id(), refund.id(), OperationType.REFUND, attempt, refund.amount()));
    }

    private void send(UUID operationId) {
        outbox.add(Topology.EXCHANGE, Topology.PAYMENT_COMMANDS,
                ExecuteOperation.newBuilder().setOperationId(operationId.toString()).build());
    }

    /** Decides on a next operation. Must run in the transaction that holds the lock on the payment. */
    void plan(Payment payment, OperationType type, int attempt, String reason) {
        if (payment.status() != type.running()) {
            store.move(payment, type.running(), reason);
        }
        send(store.planOperation(payment.id(), null, type, attempt, payment.amount()));
    }

    private Duration delay(int checks) {
        Duration max = properties.recovery().maxCheckInterval();
        Duration delay = properties.recovery().firstCheck().multipliedBy(1L << Math.min(checks, 20));
        return delay.compareTo(max) < 0 ? delay : max;
    }

    /** Would mean that the provider broke its promise. Reconciliation is the last line of defence for that. */
    private static void warnIfContradicting(Operation operation, Outcome outcome) {
        boolean contradiction = switch (outcome) {
            case Outcome.Approved a -> operation.status() != Operation.Status.APPROVED;
            case Outcome.Declined d -> operation.status() != Operation.Status.DECLINED;
            default -> false;
        };
        if (contradiction) {
            log.error("operation {} is {}, but the provider now reports {}", operation.id(), operation.status(), outcome);
        }
    }

    static boolean waitsForAnswer(PaymentStatus status) {
        return status == PaymentStatus.AUTHORIZING || status == PaymentStatus.AUTHORIZATION_UNKNOWN;
    }
}
