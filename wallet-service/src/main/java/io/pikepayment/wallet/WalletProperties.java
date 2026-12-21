package io.pikepayment.wallet;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("wallet")
public record WalletProperties(String currency, String journeyUrl, Session session, List<String> allowedOrigins, int passwordHashStrength,
                               Login login, Ledger ledger, Payment payment, Retry retry) {

    public record Session(Duration ttl, boolean secureCookie) {
    }

    /** After this many failed logins for one email within the window, logins for it wait. */
    public record Login(int maxFailures, Duration window) {
    }

    public record Ledger(String target, Duration deadline) {
    }

    /**
     * The wallet is a merchant of the payment service: a top-up is a card payment to it.
     *
     * @param merchantId    the wallet merchant's id, whose captured payments back the top-ups in the ledger
     * @param webhookSecret signs the webhooks the payment service sends us
     */
    public record Payment(String baseUrl, String apiKey, String merchantId, String webhookSecret, Duration connectTimeout,
                          Duration readTimeout, Duration webhookTolerance) {
    }

    public record Retry(boolean enabled, Duration pollInterval, Duration firstCheck, Duration maxCheckInterval, Duration lease) {
    }
}
