package io.pikepayment.wallet.payment;

import java.util.UUID;

/** The payment service, from the side of one of its merchants. */
public interface PaymentGateway {

    /** What the payment service says about a payment; status is one of its payment statuses. */
    record Payment(UUID id, String status, String reason) {
    }

    sealed interface Reply {
    }

    record Known(Payment payment) implements Reply {
    }

    /** No answer: the payment may or may not exist. Asking again with the same key is safe. */
    record NoAnswer() implements Reply {
    }

    /** The payment service refused the request; asking again will not help. */
    record Refused(String detail) implements Reply {
    }

    /** Idempotent by the key: the same key always gives the same payment. */
    Reply start(String idempotencyKey, long amount, String currency, String cardToken);

    Reply get(UUID paymentId);
}
