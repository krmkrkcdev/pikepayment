package io.pikepayment.simulator;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/** Tells the payment service about a result outside of the original request. Best effort, like the real ones. */
@Component
public class Callbacks {

    private static final Logger log = LoggerFactory.getLogger(Callbacks.class);

    private final RestClient http;
    private final JsonMapper json;
    private final SimulatorProperties properties;

    public Callbacks(RestClient.Builder http, JsonMapper json, SimulatorProperties properties) {
        this.http = http.build();
        this.json = json;
        this.properties = properties;
    }

    public void send(ProviderBooks.Result result) {
        String body = json.writeValueAsString(result);
        try {
            http.post().uri(properties.callbackUrl()).contentType(MediaType.APPLICATION_JSON)
                    .header("X-Provider-Signature", sign(body)).body(body).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.info("callback for operation {} was not delivered: {}", result.operationRef(), e.getMessage());
        }
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.callbackSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
