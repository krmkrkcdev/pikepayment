package io.pikepayment.wallet.account;

import io.pikepayment.wallet.WalletProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Slows down password guessing for one email: after a few failures, logins for it wait until the oldest failure is
 * out of the window. Kept in memory, so every instance counts on its own; enough for a demonstration, see the guide.
 */
@Component
public class LoginThrottle {

    public static class TooManyAttemptsException extends RuntimeException {
        private final Duration retryAfter;

        TooManyAttemptsException(Duration retryAfter) {
            this.retryAfter = retryAfter;
        }

        public Duration retryAfter() {
            return retryAfter;
        }
    }

    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int maxFailures;
    private final Duration window;

    public LoginThrottle(Clock clock, WalletProperties properties) {
        this.clock = clock;
        this.maxFailures = properties.login().maxFailures();
        this.window = properties.login().window();
    }

    void check(String email) {
        Instant now = clock.instant();
        failures.computeIfPresent(email, (key, times) -> {
            synchronized (times) {
                while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(window))) {
                    times.pollFirst();
                }
                if (times.size() >= maxFailures) {
                    throw new TooManyAttemptsException(Duration.between(now, times.peekFirst().plus(window)));
                }
                return times.isEmpty() ? null : times;
            }
        });
    }

    void failed(String email) {
        Deque<Instant> times = failures.computeIfAbsent(email, key -> new ArrayDeque<>());
        synchronized (times) {
            times.addLast(clock.instant());
        }
    }

    void succeeded(String email) {
        failures.remove(email);
    }
}
