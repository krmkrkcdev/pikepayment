package io.pikepayment.payment;

import io.pikepayment.payment.domain.Commission;
import io.pikepayment.payment.domain.OperationType;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.PaymentStore;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Use cases of the public API. */
@Service
public class Payments {

    public record NewPayment(long amount, String currency, String cardToken, boolean autoCapture) {

        /** Over the meaning of the request, not its bytes: another key order or whitespace is the same request. */
        byte[] hash() {
            return Hashes.sha256(amount + "|" + currency + "|" + cardToken + "|" + autoCapture);
        }
    }

    /** @param replayed true if this is the stored answer of an earlier request */
    public record Answer(int status, String body, boolean replayed) {
    }

    public static class KeyReusedException extends RuntimeException {
    }

    public static class NotFoundException extends RuntimeException {
    }

    public static class NotAllowedException extends RuntimeException {
        public NotAllowedException(String message) {
            super(message);
        }
    }

    private final PaymentStore store;
    private final Operations operations;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final PaymentProperties properties;

    public Payments(PaymentStore store, Operations operations, TransactionTemplate transaction, Clock clock, PaymentProperties properties) {
        this.store = store;
        this.operations = operations;
        this.transaction = transaction;
        this.clock = clock;
        this.properties = properties;
    }

    public Answer create(Merchant merchant, String key, NewPayment request, Function<Payment, String> toJson) {
        UUID paymentId = UUID.randomUUID();
        UUID operationId = transaction.execute(tx -> {
            if (!store.claimKey(merchant.id(), key, request.hash(), paymentId)) {
                return null;
            }
            long commission = Commission.of(request.amount(), merchant.commissionBps(), merchant.commissionFixed());
            store.insertPayment(new Payment(paymentId, merchant.id(), request.amount(), request.currency(), commission,
                    request.cardToken(), request.autoCapture(), PaymentStatus.AUTHORIZING, null, 0, clock.instant()));
            return store.planOperation(paymentId, null, OperationType.AUTHORIZE, 1, request.amount());
        });
        if (operationId == null) {
            return repeat(merchant, key, request, toJson);
        }
        operations.execute(operationId);
        Payment payment = store.payment(paymentId).orElseThrow();
        Answer answer = new Answer(statusCode(payment), toJson.apply(payment), false);
        store.saveResponse(merchant.id(), key, answer.status(), answer.body());
        return answer;
    }

    private Answer repeat(Merchant merchant, String key, NewPayment request, Function<Payment, String> toJson) {
        PaymentStore.IdempotencyRecord first = store.key(merchant.id(), key);
        if (!MessageDigest.isEqual(first.requestHash(), request.hash())) {
            throw new KeyReusedException();
        }
        if (first.responseStatus() != null) {
            return new Answer(first.responseStatus(), first.responseBody(), true);
        }
        // The first request is still running, or its process died before answering. Either way the payment
        // exists and is being taken care of, so report where it stands instead of starting another one.
        Payment payment = store.payment(first.resourceId()).orElseThrow();
        return new Answer(statusCode(payment), toJson.apply(payment), true);
    }

    private static int statusCode(Payment payment) {
        return Operations.waitsForAnswer(payment.status()) ? 202 : 201;
    }

    public Payment get(Merchant merchant, UUID paymentId) {
        // "Not yours" and "does not exist" look the same, so ids cannot be probed.
        return store.payment(paymentId).filter(p -> p.merchantId().equals(merchant.id())).orElseThrow(NotFoundException::new);
    }

    public Payment capture(Merchant merchant, UUID paymentId) {
        return request(merchant, paymentId, OperationType.CAPTURE);
    }

    public Payment voidPayment(Merchant merchant, UUID paymentId) {
        return request(merchant, paymentId, OperationType.VOID);
    }

    /** Repeating a request that is already running or done returns the current state. */
    private Payment request(Merchant merchant, UUID paymentId, OperationType type) {
        get(merchant, paymentId);
        return transaction.execute(tx -> {
            Payment payment = store.lockPayment(paymentId);
            if (payment.status() == PaymentStatus.AUTHORIZED) {
                operations.plan(payment, type, 1, "requested_by_merchant");
                return store.payment(paymentId).orElseThrow();
            }
            boolean repeated = switch (type) {
                case CAPTURE -> payment.status() == PaymentStatus.CAPTURING || payment.status() == PaymentStatus.CAPTURE_UNKNOWN
                        || payment.status() == PaymentStatus.CAPTURED || payment.status() == PaymentStatus.COMPLETED;
                case VOID -> payment.status() == PaymentStatus.VOIDING || payment.status() == PaymentStatus.VOID_UNKNOWN
                        || payment.status() == PaymentStatus.VOIDED;
                case AUTHORIZE, REFUND -> false;
            };
            if (!repeated) {
                throw new NotAllowedException("a payment in state " + payment.status() + " does not allow " + type);
            }
            return payment;
        });
    }

    /** For operators: ask the provider again about a payment that automation gave up on. */
    public int recheck(UUID paymentId) {
        Duration giveUpAfter = properties.recovery().giveUpAfter();
        return store.reopen(paymentId, clock.instant().plus(giveUpAfter));
    }
}
