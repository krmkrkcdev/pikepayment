package io.pikepayment.payment.demo;

import io.pikepayment.payment.PaymentProperties;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Uses an admin endpoint that only the simulator has; a real provider would offer its reports instead. */
@Component
@ConditionalOnBooleanProperty("payment.demo.enabled")
class HttpProviderBooksReader implements ProviderBooksReader {

    private final RestClient http;

    HttpProviderBooksReader(RestClient.Builder builder, PaymentProperties properties) {
        this.http = builder.baseUrl(properties.provider().baseUrl()).build();
    }

    @Override
    public Optional<List<Movement>> movementsOf(UUID paymentId) {
        try {
            return Optional.ofNullable(http.get().uri("/admin/transactions?payment={id}", paymentId).retrieve()
                    .body(new ParameterizedTypeReference<List<Movement>>() { }));
        } catch (RestClientException e) {
            return Optional.empty();
        }
    }
}
