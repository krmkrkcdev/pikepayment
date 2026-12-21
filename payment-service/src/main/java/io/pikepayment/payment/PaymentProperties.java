package io.pikepayment.payment;

import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payment")
public record PaymentProperties(String adminToken, Provider provider, Recovery recovery, Ledger ledger, Webhook webhook) {

    public record Ledger(String target, Duration deadline) {
    }

    /** @param trustedHosts hosts that may have an internal address; empty in production */
    public record Webhook(String encryptionKey, Set<String> trustedHosts, boolean httpAllowed) {

        public Webhook {
            trustedHosts = trustedHosts == null ? Set.of() : Set.copyOf(trustedHosts);
        }
    }

    public record Provider(URI baseUrl, String callbackSecret, Duration connectTimeout, Duration readTimeout,
                           Duration requestValidity, Duration clockMargin) {
    }

    public record Recovery(Duration pollInterval, Duration firstCheck, Duration maxCheckInterval, Duration giveUpAfter) {
    }
}
