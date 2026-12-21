package io.pikepayment.payment.webhook;

import io.pikepayment.payment.PaymentProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.stereotype.Component;

@Component
public class WebhookSender {

    public record Result(boolean accepted, String description) {
    }

    private static final int TIMEOUT_SECONDS = 5;

    private final CloseableHttpClient http;
    private final PublicAddresses addresses;

    public WebhookSender(PaymentProperties properties) {
        this.addresses = new PublicAddresses(properties.webhook().trustedHosts(), properties.webhook().httpAllowed());
        this.http = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(addresses)
                        .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                                .setSocketTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build())
                // A redirect would be an address that the merchant never registered.
                .disableRedirectHandling()
                .disableCookieManagement()
                // Retries are planned by us, with pauses. A hidden one would break the count.
                .disableAutomaticRetries()
                .build();
    }

    public void requireValid(String url) {
        addresses.requireValid(url);
    }

    public Result send(String url, UUID eventId, String signature, String body) {
        HttpPost request = new HttpPost(url);
        request.setHeader("PikePayment-Event-Id", eventId.toString());
        request.setHeader("PikePayment-Signature", signature);
        request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
        try {
            // Only the status matters. The body is not read, so it cannot fill our memory.
            return http.execute(request, response -> new Result(response.getCode() / 100 == 2, "HTTP " + response.getCode()));
        } catch (IOException e) {
            return new Result(false, e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() throws IOException {
        http.close();
    }
}
