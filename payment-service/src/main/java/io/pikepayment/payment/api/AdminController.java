package io.pikepayment.payment.api;

import io.pikepayment.payment.Payments;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.store.Merchant;
import io.pikepayment.payment.store.PaymentStore;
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
                                 @PositiveOrZero long commissionFixed) {
    }

    /** @param apiKey shown once; only its hash is stored */
    public record CreatedMerchant(UUID id, String apiKey) {
    }

    private final PaymentStore store;
    private final Payments payments;
    private final SecureRandom random = new SecureRandom();

    public AdminController(PaymentStore store, Payments payments) {
        this.store = store;
        this.payments = payments;
    }

    @PostMapping("/merchants")
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedMerchant createMerchant(@Valid @RequestBody CreateMerchant request) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String apiKey = "pp_" + HexFormat.of().formatHex(secret);
        Merchant merchant = new Merchant(UUID.randomUUID(), request.name(), request.commissionBps(), request.commissionFixed());
        store.insertMerchant(merchant, Hashes.sha256(apiKey));
        return new CreatedMerchant(merchant.id(), apiKey);
    }

    @PostMapping("/payments/{id}/recheck")
    public Map<String, Integer> recheck(@PathVariable UUID id) {
        return Map.of("reopenedOperations", payments.recheck(id));
    }
}
