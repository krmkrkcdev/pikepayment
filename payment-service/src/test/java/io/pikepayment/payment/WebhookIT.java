package io.pikepayment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.webhook.Webhooks;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/** Delivers to a real HTTP server on this machine, which plays the merchant. */
class WebhookIT extends PaymentTest {

    private record Received(String eventId, String signature, String body) {
    }

    @Autowired
    Webhooks webhooks;

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private volatile int answer = 200;
    private HttpServer shop;
    private String secret;

    @BeforeEach
    void openShop() throws IOException {
        shop = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        shop.createContext("/hook", exchange -> {
            received.add(new Received(exchange.getRequestHeaders().getFirst("PikePayment-Event-Id"),
                    exchange.getRequestHeaders().getFirst("PikePayment-Signature"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            if (answer == 302) {
                exchange.getResponseHeaders().add("Location", "/hook");
            }
            exchange.sendResponseHeaders(answer, -1);
            exchange.close();
        });
        shop.start();
        register("http://localhost:" + shop.getAddress().getPort() + "/hook");
    }

    @AfterEach
    void closeShop() {
        shop.stop(0);
    }

    @Test
    void theMerchantCanVerifyWhoSentAnEventAndWhen() {
        UUID payment = completedPaymentWithEvents();
        deliverWebhooks();
        assertThat(received).extracting(r -> json.readTree(r.body()).get("type").asString())
                .containsExactly("payment.authorized", "payment.captured");
        Received event = received.getLast();
        assertThat(json.readTree(event.body()).get("data").get("paymentId").asString()).isEqualTo(payment.toString());

        // This is what the documentation tells merchants to do.
        String[] parts = event.signature().split(",");
        String timestamp = parts[0].substring("t=".length());
        assertThat(parts[1]).isEqualTo("v1=" + Hashes.hmacSha256(secret, timestamp + "." + event.body()));
        assertThat(Long.parseLong(timestamp)).isEqualTo(clock.instant().getEpochSecond());
    }

    @Test
    void aFailedDeliveryIsRepeatedWithGrowingPausesAndEndsAfterEightAttempts() {
        create("key", body(10_000, "tok_ok", false));
        answer = 500;
        List<Duration> pauses = new java.util.ArrayList<>();
        for (int attempt = 1; attempt <= 8; attempt++) {
            Instant now = clock.instant();
            assertThat(deliverWebhooks()).isEqualTo(1);
            List<OffsetDateTime> next = jdbc.query("SELECT deliver_at FROM outbox WHERE routing_key = 'payment.webhooks'",
                    (rs, n) -> rs.getObject(1, OffsetDateTime.class));
            if (!next.isEmpty()) {
                Duration pause = Duration.ofMillis(Math.round(Duration.between(now, next.getFirst().toInstant()).toNanos() / 1e6));
                pauses.add(pause);
                clock.advance(pause);
            }
        }
        assertThat(pauses).hasSize(7).isSorted();
        assertThat(pauses.getFirst()).isEqualTo(Duration.ofSeconds(10));
        assertThat(pauses.getLast()).isEqualTo(Duration.ofHours(12));
        assertThat(received).hasSize(8).extracting(Received::eventId).containsOnly(received.getFirst().eventId());
        assertThat(event().get("status").asString()).isEqualTo("EXHAUSTED");

        answer = 200;
        assertThat(post("/v1/webhooks/" + event().get("id").asString() + "/resend")).hasStatus(202);
        deliverWebhooks();
        assertThat(event().get("status").asString()).isEqualTo("DELIVERED");
    }

    @Test
    void aCommandDeliveredTwiceSendsOnce() throws Exception {
        create("key", body(10_000, "tok_ok", false));
        answer = 500;
        byte[] command = jdbc.queryForObject("SELECT payload FROM outbox WHERE routing_key = 'payment.webhooks'", byte[].class);
        saga.deliverWebhook(command);
        saga.deliverWebhook(command);
        assertThat(received).hasSize(1);
    }

    @Test
    void aRedirectIsAFailureAndIsNotFollowed() {
        create("key", body(10_000, "tok_ok", false));
        answer = 302;
        deliverWebhooks();
        assertThat(received).hasSize(1);
        assertThat(event().get("lastResult").asString()).isEqualTo("HTTP 302");
    }

    @Test
    void internalAddressesAreNeverCalled() {
        for (String host : List.of("127.0.0.1", "2130706433", "[::1]", "[::ffff:127.0.0.1]", "0.0.0.0")) {
            register("http://" + host + ":" + shop.getAddress().getPort() + "/hook");
            create("key", body(10_000, "tok_ok", false));
            deliverWebhooks();
            assertThat(received).as(host).isEmpty();
            // Refused by our check, and not merely a connection that failed.
            assertThat(event().get("lastResult").asString()).as(host).isEqualTo("UnknownHostException");
        }
    }

    @Test
    void addressesInDisguiseCannotEvenBeRegistered() {
        for (String host : List.of("0x7f.1", "user@localhost")) {
            assertThat(tryToRegister("http://" + host + "/hook")).as(host).hasStatus(400);
        }
    }

    @Test
    void theSecretIsNotStoredInPlainText() {
        assertThat(secret).startsWith("whsec_");
        byte[] stored = jdbc.queryForObject("SELECT webhook_secret FROM merchant ORDER BY webhook_secret IS NULL, created_at DESC LIMIT 1", byte[].class);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(secret.substring(0, 12));
    }

    @Test
    void merchantsCannotResendEventsOfOthers() {
        create("key", body(10_000, "tok_ok", false));
        String id = event().get("id").asString();
        apiKey = createMerchant();
        assertThat(post("/v1/webhooks/" + id + "/resend")).hasStatus(404);
    }

    private UUID completedPaymentWithEvents() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        deliverMessages();
        ledgerReports(io.pikepayment.contracts.messages.v1.LedgerEvent.newBuilder().setCapturePosted(
                io.pikepayment.contracts.messages.v1.CapturePosted.newBuilder().setPaymentId(id.toString())).build());
        return id;
    }

    /** Plays the broker for webhooks. Does not wait for the planned time. */
    private int deliverWebhooks() {
        List<Map.Entry<Long, byte[]>> commands = jdbc.query("SELECT seq, payload FROM outbox WHERE routing_key = 'payment.webhooks' ORDER BY seq",
                (rs, n) -> Map.entry(rs.getLong(1), rs.getBytes(2)));
        commands.forEach(c -> {
            jdbc.update("DELETE FROM outbox WHERE seq = ?", c.getKey());
            try {
                saga.deliverWebhook(c.getValue());
            } catch (com.google.protobuf.InvalidProtocolBufferException e) {
                throw new IllegalStateException(e);
            }
        });
        return commands.size();
    }

    /** The newest event of the merchant. */
    private JsonNode event() {
        MvcTestResult result = http.get().uri("/v1/webhooks").header("Authorization", "Bearer " + apiKey).exchange();
        return json.readTree(text(result)).get(0);
    }

    private void register(String url) {
        MvcTestResult result = tryToRegister(url);
        assertThat(result).hasStatus(201);
        JsonNode created = json.readTree(text(result));
        apiKey = created.get("apiKey").asString();
        secret = created.get("webhookSecret").asString();
    }

    private MvcTestResult tryToRegister(String url) {
        return http.post().uri("/admin/merchants").header("X-Admin-Token", "dev-admin-token").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"commissionBps\":250,\"commissionFixed\":25,\"webhookUrl\":\"" + url + "\"}").exchange();
    }
}
