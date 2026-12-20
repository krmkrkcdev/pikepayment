package io.pikepayment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.pikepayment.payment.domain.Outcome;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.http.MediaType;

@AutoConfigureTracing
class ObservabilityIT extends PaymentTest {

    @Autowired
    BusinessMetrics metrics;
    @Autowired
    MeterRegistry registry;

    /** The relay sends the message later and from another thread. Without the stored header the trace would end here. */
    @Test
    void aMessageBelongsToTheTraceOfTheRequestThatCausedIt() {
        String trace = "4bf92f3577b34da6a3ce929d0e0e4736";
        http.post().uri("/v1/payments").header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", "key")
                .header("traceparent", "00-" + trace + "-00f067aa0ba902b7-01")
                .contentType(MediaType.APPLICATION_JSON).content(body(10_000, "tok_ok", true)).exchange();
        assertThat(jdbc.queryForObject("SELECT traceparent FROM outbox WHERE routing_key = 'payment.commands'", String.class))
                .startsWith("00-" + trace + "-").endsWith("-01");
    }

    @Test
    void openQuestionsAreCountedAndTheCountGoesDownAgain() {
        metrics.sample();
        double before = unresolved();
        provider.onSend = o -> {
            provider.approve(o);
            return new Outcome.Unknown("timeout");
        };
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 202);
        metrics.sample();
        assertThat(unresolved()).isEqualTo(before + 1);

        clock.advance(Duration.ofSeconds(2));
        recovery.resolveOverdue();
        assertThat(status(id).unknown()).isFalse();
        metrics.sample();
        assertThat(unresolved()).isLessThanOrEqualTo(before);
    }

    @Test
    void aBrokerThatCannotBeAskedIsNotReportedAsAnEmptyQueue() {
        metrics.sample();
        assertThat(registry.get("queue.depth").tag("queue", "payment.commands").gauge().value()).isNaN();
    }

    private double unresolved() {
        return registry.get("payments.unresolved").tag("status", "AUTHORIZATION_UNKNOWN").gauge().value();
    }
}
