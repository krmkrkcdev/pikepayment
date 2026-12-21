package io.pikepayment.wallet.payment;

import io.pikepayment.wallet.WalletProperties;
import io.pikepayment.wallet.money.MoneyRequests;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Webhooks from the payment service. Anybody can send a request here, so it must carry the signature that only the
 * payment service can make: HMAC-SHA256 with our webhook secret over "timestamp.body". Even a valid webhook is only
 * a hint; the payment is then read from the payment service.
 */
@RestController
public class WebhookController {

    private final MoneyRequests requests;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final Clock clock;
    private final byte[] secret;
    private final Duration tolerance;

    public WebhookController(MoneyRequests requests, JdbcTemplate jdbc, JsonMapper json, Clock clock, WalletProperties properties) {
        this.requests = requests;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.secret = properties.payment().webhookSecret().getBytes(StandardCharsets.UTF_8);
        this.tolerance = properties.payment().webhookTolerance();
    }

    @PostMapping("/payment-webhooks")
    public ResponseEntity<Void> receive(@RequestHeader("PikePayment-Event-Id") UUID eventId,
                                        @RequestHeader("PikePayment-Signature") String signature, @RequestBody String body) {
        if (!genuine(signature, body)) {
            return ResponseEntity.status(401).build();
        }
        Integer seen = jdbc.queryForObject("SELECT count(*) FROM webhook_event WHERE event_id = ?", Integer.class, eventId);
        if (seen > 0) {
            return ResponseEntity.ok().build();
        }
        JsonNode paymentId = json.readTree(body).path("data").path("paymentId");
        if (paymentId.isString()) {
            requests.paymentChanged(UUID.fromString(paymentId.asString()));
        }
        // Recorded after the work: if the work fails, we answer 500 and the payment service sends the webhook again.
        jdbc.update("INSERT INTO webhook_event (event_id) VALUES (?) ON CONFLICT DO NOTHING", eventId);
        return ResponseEntity.ok().build();
    }

    /** t=<epoch seconds>,v1=<hex HMAC>. A signature older than the tolerance is refused, so a copied webhook expires. */
    boolean genuine(String header, String body) {
        if (secret.length == 0) {
            return false;
        }
        String timestamp = null;
        String given = null;
        for (String part : header.split(",")) {
            if (part.startsWith("t=")) {
                timestamp = part.substring(2);
            } else if (part.startsWith("v1=")) {
                given = part.substring(3);
            }
        }
        if (timestamp == null || given == null) {
            return false;
        }
        long sentAt;
        try {
            sentAt = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return false;
        }
        if (Duration.between(Instant.ofEpochSecond(sentAt), clock.instant()).abs().compareTo(tolerance) > 0) {
            return false;
        }
        byte[] expected = hmac(timestamp + "." + body).getBytes(StandardCharsets.UTF_8);
        // Constant time: how long the comparison takes must not tell how much of a guess was right.
        return MessageDigest.isEqual(expected, given.getBytes(StandardCharsets.UTF_8));
    }

    private String hmac(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
