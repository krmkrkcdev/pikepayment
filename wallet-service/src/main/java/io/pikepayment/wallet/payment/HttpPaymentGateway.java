package io.pikepayment.wallet.payment;

import io.pikepayment.wallet.WalletProperties;
import java.net.http.HttpClient;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class HttpPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(HttpPaymentGateway.class);

    private record Body(UUID id, String status, String reason) {
    }

    private final RestClient http;

    public HttpPaymentGateway(RestClient.Builder builder, WalletProperties properties) {
        WalletProperties.Payment p = properties.payment();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(p.connectTimeout()).build());
        factory.setReadTimeout(p.readTimeout());
        this.http = builder.baseUrl(p.baseUrl()).requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + p.apiKey())
                .build();
    }

    @Override
    public Reply start(String idempotencyKey, long amount, String currency, String cardToken) {
        return call(() -> http.post().uri("/v1/payments").header("Idempotency-Key", idempotencyKey).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", amount, "currency", currency, "cardToken", cardToken, "autoCapture", true))
                .retrieve().body(Body.class));
    }

    @Override
    public Reply get(UUID paymentId) {
        return call(() -> http.get().uri("/v1/payments/{id}", paymentId).retrieve().body(Body.class));
    }

    private static Reply call(java.util.function.Supplier<Body> call) {
        try {
            Body body = call.get();
            return new Known(new Payment(body.id(), body.status(), body.reason()));
        } catch (HttpClientErrorException e) {
            // 4xx: the request itself is wrong. 409 and 429 mean "not now" and are worth another try.
            if (e.getStatusCode().value() == 409 || e.getStatusCode().value() == 429) {
                return new NoAnswer();
            }
            log.warn("payment service refused: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            return new Refused(e.getStatusCode().toString());
        } catch (RestClientException e) {
            log.warn("payment service did not answer: {}", e.toString());
            return new NoAnswer();
        }
    }
}
