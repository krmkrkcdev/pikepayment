package io.pikepayment.payment.api;

import io.pikepayment.payment.Payments;
import io.pikepayment.payment.Refunds;
import io.pikepayment.payment.security.AccessControl;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.Refund;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class RefundController {

    public record CreateRefund(@Positive long amount) {
    }

    public record RefundView(UUID id, UUID paymentId, String status, String reason, long amount, long commissionReturned, Instant createdAt) {

        public static RefundView of(Refund r) {
            return new RefundView(r.id(), r.paymentId(), r.status().name(), r.statusReason(), r.amount(), r.commissionReturned(), r.createdAt());
        }
    }

    private final Refunds refunds;
    private final JsonMapper json;

    public RefundController(Refunds refunds, JsonMapper json) {
        this.refunds = refunds;
        this.json = json;
    }

    @PostMapping("/v1/payments/{paymentId}/refunds")
    public ResponseEntity<String> create(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant, @PathVariable UUID paymentId,
                                         @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreateRefund request) {
        PaymentController.requireKey(key);
        Payments.Answer answer = refunds.create(merchant, paymentId, key, request.amount(), r -> json.writeValueAsString(RefundView.of(r)));
        return ResponseEntity.status(answer.status()).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotent-Replayed", String.valueOf(answer.replayed())).body(answer.body());
    }

    @GetMapping("/v1/refunds/{id}")
    public RefundView get(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant, @PathVariable UUID id) {
        return RefundView.of(refunds.get(merchant, id));
    }
}
