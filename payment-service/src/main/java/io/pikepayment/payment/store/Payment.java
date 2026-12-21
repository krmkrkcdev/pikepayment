package io.pikepayment.payment.store;

import io.pikepayment.payment.domain.PaymentStatus;
import java.time.Instant;
import java.util.UUID;

public record Payment(UUID id, UUID merchantId, long amount, String currency, long commission, String cardToken,
                      boolean autoCapture, PaymentStatus status, String statusReason, long refundedAmount, Instant createdAt) {
}
