package io.pikepayment.simulator;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("simulator")
public record SimulatorProperties(Duration hang, Duration lateDelay, URI callbackUrl, String callbackSecret) {
}
