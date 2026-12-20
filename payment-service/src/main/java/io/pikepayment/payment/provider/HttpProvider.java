package io.pikepayment.payment.provider;

import io.pikepayment.payment.PaymentProperties;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.store.Operation;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class HttpProvider implements Provider {

    record Request(UUID operationRef, UUID businessRef, UUID paymentRef, long amount, String currency, String cardToken,
                   Instant validUntil) {
    }

    public record Result(UUID transactionId, UUID operationRef, boolean approved, String declineCode, Instant processedAt) {

        public Outcome toOutcome() {
            return approved ? new Outcome.Approved(transactionId, processedAt)
                    : new Outcome.Declined(transactionId, declineCode, processedAt);
        }
    }

    private final RestClient http;

    public HttpProvider(RestClient.Builder builder, PaymentProperties properties) {
        PaymentProperties.Provider config = properties.provider();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(config.connectTimeout()).build());
        factory.setReadTimeout(config.readTimeout());
        this.http = builder.baseUrl(config.baseUrl()).requestFactory(factory).build();
    }

    @Override
    public Outcome send(Operation o) {
        try {
            Result result = http.post().uri("/v1/operations/{type}", o.type().name().toLowerCase(Locale.ROOT))
                    .body(new Request(o.id(), o.refundId() == null ? o.paymentId() : o.refundId(), o.paymentId(), o.amount(), o.currency(), o.cardToken(), o.validUntil()))
                    .retrieve().body(Result.class);
            return result == null ? new Outcome.Unknown("empty_response") : result.toOutcome();
        } catch (RestClientException e) {
            // Timeouts, broken connections, 5xx and even unexpected 4xx: none of them proves that nothing happened.
            return new Outcome.Unknown(e.getClass().getSimpleName());
        }
    }

    @Override
    public Optional<Outcome> find(UUID operationId) {
        try {
            Result result = http.get().uri("/v1/operations/{id}", operationId).retrieve().body(Result.class);
            return Optional.of(result == null ? new Outcome.Unknown("empty_response") : result.toOutcome());
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            return Optional.of(new Outcome.Unknown(e.getClass().getSimpleName()));
        }
    }
}
