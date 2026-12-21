package io.pikepayment.wallet;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("wallet")
public record WalletProperties(String currency, Session session, List<String> allowedOrigins, int passwordHashStrength,
                               Login login, Ledger ledger, Retry retry) {

    public record Session(Duration ttl, boolean secureCookie) {
    }

    /** After this many failed logins for one email within the window, logins for it wait. */
    public record Login(int maxFailures, Duration window) {
    }

    public record Ledger(String target, Duration deadline) {
    }

    public record Retry(boolean enabled, Duration pollInterval, Duration firstCheck, Duration maxCheckInterval, Duration lease) {
    }
}
