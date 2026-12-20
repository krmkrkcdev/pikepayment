package io.pikepayment.payment;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payment")
public record PaymentProperties(String adminToken, Provider provider, Recovery recovery) {

    public record Provider(URI baseUrl, String callbackSecret, Duration connectTimeout, Duration readTimeout,
                           Duration requestValidity, Duration clockMargin) {
    }

    public record Recovery(Duration pollInterval, Duration firstCheck, Duration maxCheckInterval, Duration giveUpAfter) {
    }
}
