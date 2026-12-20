package io.pikepayment.payment.api;

import io.pikepayment.payment.Payments;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.security.SecretBox;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.webhook.WebhookSender;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin")
public class AdminController {

    public record CreateMerchant(@NotBlank String name, @PositiveOrZero @Max(10_000) int commissionBps,
                                 @PositiveOrZero long commissionFixed, String webhookUrl) {
    }

    /**
     * @param apiKey        shown once; only its hash is stored
     * @param webhookSecret shown once; null without a webhook address
     */
    public record CreatedMerchant(UUID id, String apiKey, String webhookSecret) {
    }

    private final PaymentStore store;
    private final Payments payments;
    private final WebhookSender webhookSender;
    private final SecretBox secrets;
    private final SecureRandom random = new SecureRandom();

    public AdminController(PaymentStore store, Payments payments, WebhookSender webhookSender, SecretBox secrets) {
        this.store = store;
        this.webhookSender = webhookSender;
        this.secrets = secrets;
        this.payments = payments;
    }

    @PostMapping("/merchants")
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedMerchant createMerchant(@Valid @RequestBody CreateMerchant request) {
        String apiKey = "pp_" + randomSecret();
        String webhookSecret = null;
        if (request.webhookUrl() != null) {
            webhookSender.requireValid(request.webhookUrl());
            webhookSecret = "whsec_" + randomSecret();
        }
        Merchant merchant = new Merchant(UUID.randomUUID(), request.name(), request.commissionBps(), request.commissionFixed());
        store.insertMerchant(merchant, Hashes.sha256(apiKey), request.webhookUrl(), webhookSecret == null ? null : secrets.seal(webhookSecret));
        return new CreatedMerchant(merchant.id(), apiKey, webhookSecret);
    }

    private String randomSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    @PostMapping("/payments/{id}/recheck")
    public Map<String, Integer> recheck(@PathVariable UUID id) {
        return Map.of("reopenedOperations", payments.recheck(id));
    }
}
