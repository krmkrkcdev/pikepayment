package io.pikepayment.payment.api;

import io.pikepayment.payment.Payments;
import io.pikepayment.payment.ledger.LedgerClient;
import io.pikepayment.payment.security.AccessControl;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.webhook.Webhooks;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A merchant's own money and webhooks. */
@RestController
@RequestMapping("/v1")
public class MerchantController {

    public record CreatePayout(@Positive long amount, @NotNull @Pattern(regexp = "TRY|USD|EUR") String currency) {
    }

    public record Payout(String id, long amount, String currency) {
    }

    private final LedgerClient ledger;
    private final Webhooks webhooks;

    public MerchantController(LedgerClient ledger, Webhooks webhooks) {
        this.ledger = ledger;
        this.webhooks = webhooks;
    }

    @GetMapping("/balance")
    public ResponseEntity<LedgerClient.Balance> balance(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant,
                                                        @RequestParam(defaultValue = "TRY") String currency) {
        if (!currency.matches("TRY|USD|EUR")) {
            throw new IllegalArgumentException("unknown currency");
        }
        return ledger.balance(merchant.id(), currency).map(ResponseEntity::ok).orElseGet(MerchantController::tryAgain);
    }

    /** Nothing is stored here. The id follows from the merchant and the key, so a repeated request meets the same entry in the ledger. */
    @PostMapping("/payouts")
    public ResponseEntity<Payout> payout(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant,
                                         @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreatePayout request) {
        PaymentController.requireKey(key);
        String id = HexFormat.of().formatHex(Hashes.sha256(merchant.id() + "|" + key));
        return switch (ledger.recordPayout(id, merchant.id(), request.currency(), request.amount())) {
            case DONE -> ResponseEntity.status(201).body(new Payout(id, request.amount(), request.currency()));
            case INSUFFICIENT_BALANCE -> throw new Payments.NotAllowedException("insufficient balance");
            case CONFLICT -> throw new Payments.KeyReusedException();
            case NO_ANSWER -> tryAgain();
        };
    }

    @GetMapping("/webhooks")
    public List<Webhooks.Event> webhooks(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant) {
        return webhooks.latest(merchant.id());
    }

    @PostMapping("/webhooks/{id}/resend")
    public ResponseEntity<Void> resend(@RequestAttribute(AccessControl.MERCHANT) Merchant merchant, @PathVariable UUID id) {
        return webhooks.resend(merchant.id(), id) ? ResponseEntity.accepted().build() : ResponseEntity.notFound().build();
    }

    private static <T> ResponseEntity<T> tryAgain() {
        return ResponseEntity.status(503).header("Retry-After", "1").build();
    }
}
