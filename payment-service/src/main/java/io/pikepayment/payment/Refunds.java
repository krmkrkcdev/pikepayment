package io.pikepayment.payment;

import io.pikepayment.payment.Payments.NotAllowedException;
import io.pikepayment.payment.Payments.NotFoundException;
import io.pikepayment.payment.domain.Commission;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.ledger.LedgerClient;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.store.Refund;
import io.pikepayment.payment.store.RefundStore;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The refund saga: reserve in the ledger, refund at the provider, book.
 *
 * <p>Two limits protect the money, each enforced by the service that owns the number: the refunds of a payment never
 * exceed the payment (here, under the lock of the payment), and a merchant never spends more than it has (in the ledger).
 */
@Service
public class Refunds {

    private static final Duration RESERVE_AGAIN_AFTER = Duration.ofSeconds(5);

    private final PaymentStore payments;
    private final RefundStore refunds;
    private final LedgerClient ledger;
    private final Operations operations;
    private final Announcements announcements;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public Refunds(PaymentStore payments, RefundStore refunds, LedgerClient ledger, Operations operations,
                   Announcements announcements, TransactionTemplate transaction, Clock clock) {
        this.payments = payments;
        this.refunds = refunds;
        this.ledger = ledger;
        this.operations = operations;
        this.announcements = announcements;
        this.transaction = transaction;
        this.clock = clock;
    }

    public Payments.Answer create(Merchant merchant, UUID paymentId, String key, long amount, Function<Refund, String> toJson) {
        payments.payment(paymentId).filter(p -> p.merchantId().equals(merchant.id())).orElseThrow(NotFoundException::new);
        byte[] hash = Hashes.sha256("refund|" + paymentId + "|" + amount);
        UUID refundId = UUID.randomUUID();
        boolean created = transaction.execute(tx -> {
            if (!payments.claimKey(merchant.id(), key, hash, refundId)) {
                return false;
            }
            Payment payment = payments.lockPayment(paymentId);
            if (payment.status() != PaymentStatus.COMPLETED) {
                throw new NotAllowedException("a payment in state " + payment.status() + " cannot be refunded");
            }
            long refundable = payment.amount() - payment.refundedAmount();
            if (amount > refundable) {
                throw new NotAllowedException("only " + refundable + " can still be refunded");
            }
            RefundStore.Totals before = refunds.totals(paymentId);
            long commission = Commission.returnedWith(amount, payment.amount(), payment.commission(), before.refunded(), before.commissionReturned());
            Instant now = clock.instant();
            refunds.insert(new Refund(refundId, paymentId, amount, commission, RefundStatus.RESERVING, null, now), now.plus(RESERVE_AGAIN_AFTER));
            return true;
        });
        if (!created) {
            return repeat(merchant, key, hash, toJson);
        }
        reserve(refundId);
        Payments.Answer answer = new Payments.Answer(202, toJson.apply(refunds.find(refundId).orElseThrow()), false);
        payments.saveResponse(merchant.id(), key, answer.status(), answer.body());
        return answer;
    }

    private Payments.Answer repeat(Merchant merchant, String key, byte[] hash, Function<Refund, String> toJson) {
        PaymentStore.IdempotencyRecord first = payments.key(merchant.id(), key);
        if (!MessageDigest.isEqual(first.requestHash(), hash)) {
            throw new Payments.KeyReusedException();
        }
        return first.responseStatus() != null ? new Payments.Answer(first.responseStatus(), first.responseBody(), true)
                : new Payments.Answer(202, toJson.apply(refunds.find(first.resourceId()).orElseThrow()), true);
    }

    /**
     * Asks the ledger to set the money aside. Unlike a provider call this may simply be repeated after a timeout,
     * because the ledger books one refund id once. That is the difference an idempotent callee makes.
     */
    public void reserve(UUID refundId) {
        Refund refund = refunds.find(refundId).orElseThrow();
        Payment payment = payments.payment(refund.paymentId()).orElseThrow();
        LedgerClient.Result result = refund.merchantShare() == 0 ? LedgerClient.Result.DONE
                : ledger.reserveRefund(refundId, payment.id(), payment.merchantId(), payment.currency(), refund.merchantShare());
        if (result == LedgerClient.Result.CONFLICT) {
            throw new IllegalStateException("the ledger knows refund " + refundId + " with another amount");
        }
        if (result == LedgerClient.Result.NO_ANSWER) {
            return; // stays RESERVING; recovery asks again
        }
        transaction.executeWithoutResult(tx -> {
            Payment locked = payments.lockPayment(payment.id());
            Refund current = refunds.find(refundId).orElseThrow();
            if (current.status() != RefundStatus.RESERVING) {
                return; // a parallel attempt was faster
            }
            if (result == LedgerClient.Result.DONE) {
                refunds.move(current, RefundStatus.REFUNDING, null);
                operations.planRefund(locked, current, 1);
            } else {
                refunds.move(current, RefundStatus.REJECTED, "insufficient_balance");
                announcements.refund(locked, refunds.find(refundId).orElseThrow());
            }
        });
    }

    public Refund get(Merchant merchant, UUID refundId) {
        Refund refund = refunds.find(refundId).orElseThrow(NotFoundException::new);
        payments.payment(refund.paymentId()).filter(p -> p.merchantId().equals(merchant.id())).orElseThrow(NotFoundException::new);
        return refund;
    }
}
