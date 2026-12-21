package io.pikepayment.payment.api;

import io.pikepayment.payment.Payments;
import io.pikepayment.payment.security.AccessControl;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.Payment;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1/payments")
public class PaymentController {

    /** The token pattern has no digits on purpose: a real card number is rejected before it is stored or logged. */
    public record CreateRequest(@Positive @Max(1_000_000_000_000L) long amount,
                                @NotNull @Pattern(regexp = "TRY|USD|EUR") String currency,
                                @NotNull @Pattern(regexp = "tok_[a-z_]{1,60}") String cardToken,
                                Boolean autoCapture) {
    }

    public record PaymentView(UUID id, String status, String reason, long amount, String currency, long commission,
                              long refundedAmount, Instant createdAt) {

        public static PaymentView of(Payment p) {
            return new PaymentView(p.id(), p.status().name(), p.statusReason(), p.amount(), p.currency(), p.commission(),
                    p.refundedAmount(), p.createdAt());
        }
    }

    private final Payments payments;
    private final JsonMapper json;

    public PaymentController(Payments payments, JsonMapper json) {
        this.payments = payments;
        this.json = json;
    }

    /** 201: the authorization has a result. 202: it does not have one yet; ask again or wait for the webhook. */
    @PostMapping
    public ResponseEntity<String> create(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant,
                                         @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreateRequest request) {
        requireKey(key);
        Payments.Answer answer = payments.create(merchant, key,
                new Payments.NewPayment(request.amount(), request.currency(), request.cardToken(), !Boolean.FALSE.equals(request.autoCapture())),
                payment -> json.writeValueAsString(PaymentView.of(payment)));
        return ResponseEntity.status(answer.status()).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotent-Replayed", String.valueOf(answer.replayed())).body(answer.body());
    }

    static void requireKey(String key) {
        if (key.isBlank() || key.length() > 100) {
            throw new IllegalArgumentException("Idempotency-Key must have 1 to 100 characters");
        }
    }

    @GetMapping("/{id}")
    public PaymentView get(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant, @PathVariable UUID id) {
        return PaymentView.of(payments.get(merchant, id));
    }

    @PostMapping("/{id}/capture")
    public ResponseEntity<PaymentView> capture(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant, @PathVariable UUID id) {
        return ResponseEntity.accepted().body(PaymentView.of(payments.capture(merchant, id)));
    }

    @PostMapping("/{id}/void")
    public ResponseEntity<PaymentView> voidPayment(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant, @PathVariable UUID id) {
        return ResponseEntity.accepted().body(PaymentView.of(payments.voidPayment(merchant, id)));
    }
}
