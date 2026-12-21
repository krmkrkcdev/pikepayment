package io.pikepayment.wallet.money;

import io.pikepayment.wallet.WalletProperties;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Finishes what an answer that never came left open. */
@Component
public class Retries {

    private static final Logger log = LoggerFactory.getLogger(Retries.class);

    private final RequestStore store;
    private final MoneyRequests requests;
    private final Clock clock;
    private final WalletProperties properties;

    public Retries(RequestStore store, MoneyRequests requests, Clock clock, WalletProperties properties) {
        this.store = store;
        this.requests = requests;
        this.clock = clock;
        this.properties = properties;
    }

    /** @return how many requests were tried */
    public int runOnce() {
        int tried = 0;
        for (MoneyRequest r : store.claimDue(50, clock.instant().plus(properties.retry().lease()))) {
            try {
                requests.attempt(r);
            } catch (RuntimeException e) {
                // The lease runs out and the request is tried again; one broken request must not stop the others.
                log.error("request {} failed", r.id(), e);
            }
            tried++;
        }
        return tried;
    }

    @Component
    @ConditionalOnBooleanProperty(name = "wallet.retry.enabled", matchIfMissing = true)
    static class Schedule {
        private final Retries retries;

        Schedule(Retries retries) {
            this.retries = retries;
        }

        @Scheduled(fixedDelayString = "${wallet.retry.poll-interval}")
        void run() {
            retries.runOnce();
        }
    }
}
