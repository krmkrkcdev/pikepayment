package io.pikepayment.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

class TopUpIT extends WalletTest {

    private MockHttpServletResponse topUp(Person who, String key, long amount, String card) throws Exception {
        return send(who, key, Map.of("amount", amount, "cardToken", card), "/api/top-ups");
    }

    /** What the payment service does when a payment is captured and booked. */
    private void complete(UUID paymentId, long amount) {
        ledger.capture(paymentId, amount);
        payments.set(paymentId, "COMPLETED");
    }

    private int webhook(UUID eventId, UUID paymentId, String secret, long sentAt) throws Exception {
        String body = json.writeValueAsString(Map.of("type", "payment.captured", "data", Map.of("paymentId", paymentId.toString())));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "t=" + sentAt + ",v1=" + HexFormat.of().formatHex(mac.doFinal((sentAt + "." + body).getBytes(StandardCharsets.UTF_8)));
        return mockMvc.perform(post("/payment-webhooks").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("PikePayment-Event-Id", eventId).header("PikePayment-Signature", signature)).andReturn().getResponse().getStatus();
    }

    private int webhook(UUID paymentId) throws Exception {
        return webhook(UUID.randomUUID(), paymentId, WEBHOOK_SECRET, clock.instant().getEpochSecond());
    }

    private String status(Person who, String id) throws Exception {
        return read(fetch(who, "/api/requests/" + id)).get("status").asString();
    }

    @Test
    void aCardPaymentFillsTheWalletWhenThePaymentServiceSaysItIsComplete() throws Exception {
        Person ayse = signUp("Ayse");
        var response = topUp(ayse, "top-up-1", 10_000, "tok_test_card");
        assertThat(response.getStatus()).isEqualTo(202);
        JsonNode request = read(response);
        assertThat(request.get("status").asString()).isEqualTo("PENDING");
        UUID paymentId = payments.only().id();
        assertThat(request.get("paymentId").asString()).isEqualTo(paymentId.toString());
        assertThat(balance(ayse)).isZero();

        complete(paymentId, 10_000);
        assertThat(webhook(paymentId)).isEqualTo(200);
        assertThat(status(ayse, request.get("id").asString())).isEqualTo("COMPLETED");
        assertThat(balance(ayse)).isEqualTo(10_000);
        JsonNode movement = read(fetch(ayse, "/api/wallet/movements")).get(0);
        assertThat(movement.get("kind").asString()).isEqualTo("TOP_UP");
        assertThat(movement.get("requestId").asString()).isEqualTo(request.get("id").asString());
    }

    @Test
    void aLostWebhookIsMadeUpForByAskingThePaymentService() throws Exception {
        Person ayse = signUp("Ayse");
        String id = read(topUp(ayse, "top-up-1", 10_000, "tok_test_card")).get("id").asString();
        clock.advance(Duration.ofSeconds(1));
        retries.runOnce();
        assertThat(status(ayse, id)).isEqualTo("PENDING");

        complete(payments.only().id(), 10_000);
        clock.advance(Duration.ofSeconds(2));
        retries.runOnce();
        assertThat(status(ayse, id)).isEqualTo("COMPLETED");
        assertThat(balance(ayse)).isEqualTo(10_000);
    }

    @Test
    void aWebhookThatComesTwiceOrLateCreditsOnce() throws Exception {
        Person ayse = signUp("Ayse");
        topUp(ayse, "top-up-1", 10_000, "tok_test_card");
        UUID paymentId = payments.only().id();
        complete(paymentId, 10_000);
        UUID event = UUID.randomUUID();
        long now = clock.instant().getEpochSecond();
        assertThat(webhook(event, paymentId, WEBHOOK_SECRET, now)).isEqualTo(200);
        assertThat(webhook(event, paymentId, WEBHOOK_SECRET, now)).isEqualTo(200);
        assertThat(webhook(paymentId)).isEqualTo(200);
        clock.advance(Duration.ofMinutes(1));
        retries.runOnce();
        assertThat(ledger.entries("top-up:")).isEqualTo(1);
        assertThat(balance(ayse)).isEqualTo(10_000);
    }

    @Test
    void aLostAnswerFromThePaymentServiceDoesNotMakeASecondPayment() throws Exception {
        Person ayse = signUp("Ayse");
        payments.mode = FakePayments.Mode.LOSE_ANSWER;
        JsonNode request = read(topUp(ayse, "top-up-1", 10_000, "tok_test_card"));
        assertThat(request.get("paymentId").isNull()).isTrue();

        payments.mode = FakePayments.Mode.ANSWER;
        clock.advance(Duration.ofSeconds(1));
        retries.runOnce();
        assertThat(payments.starts).isEqualTo(2);
        assertThat(payments.payments()).isEqualTo(1);
        UUID paymentId = payments.only().id();
        assertThat(read(fetch(ayse, "/api/requests/" + request.get("id").asString())).get("paymentId").asString()).isEqualTo(paymentId.toString());

        complete(paymentId, 10_000);
        webhook(paymentId);
        assertThat(balance(ayse)).isEqualTo(10_000);
    }

    @Test
    void aDeclinedOrVoidedPaymentEndsTheTopUpWithoutMoney() throws Exception {
        Person ayse = signUp("Ayse");
        String declined = read(topUp(ayse, "declined", 10_000, "tok_authorize_decline")).get("id").asString();
        payments.set(payments.only().id(), "DECLINED");
        webhook(payments.only().id());
        JsonNode view = read(fetch(ayse, "/api/requests/" + declined));
        assertThat(view.get("status").asString()).isEqualTo("FAILED");
        assertThat(view.get("reason").asString()).isEqualTo("card_declined");

        payments.reset();
        String voided = read(topUp(ayse, "voided", 10_000, "tok_capture_decline")).get("id").asString();
        payments.set(payments.only().id(), "VOIDED");
        clock.advance(Duration.ofSeconds(1));
        retries.runOnce();
        assertThat(read(fetch(ayse, "/api/requests/" + voided)).get("reason").asString()).isEqualTo("payment_voided");
        assertThat(balance(ayse)).isZero();
        assertThat(ledger.entries("top-up:")).isZero();
    }

    @Test
    void aWebhookThatIsNotSignedByThePaymentServiceIsRefused() throws Exception {
        Person ayse = signUp("Ayse");
        topUp(ayse, "top-up-1", 10_000, "tok_test_card");
        UUID paymentId = payments.only().id();
        complete(paymentId, 10_000);
        long now = clock.instant().getEpochSecond();
        assertThat(webhook(UUID.randomUUID(), paymentId, "a guessed secret", now)).isEqualTo(401);
        // A genuine webhook, recorded and played again ten minutes later.
        assertThat(webhook(UUID.randomUUID(), paymentId, WEBHOOK_SECRET, now - 600)).isEqualTo(401);
        assertThat(balance(ayse)).isZero();
    }

    @Test
    void aSignedWebhookIsOnlyAHintThePaymentServiceDecides() throws Exception {
        Person ayse = signUp("Ayse");
        String id = read(topUp(ayse, "top-up-1", 10_000, "tok_test_card")).get("id").asString();
        // The webhook says captured, the payment service still says authorizing: no money.
        assertThat(webhook(payments.only().id())).isEqualTo(200);
        assertThat(status(ayse, id)).isEqualTo("PENDING");
        assertThat(balance(ayse)).isZero();
    }

    @Test
    void theLedgerDoesNotCreditAPaymentWhoseCaptureIsNotBooked() throws Exception {
        Person ayse = signUp("Ayse");
        String id = read(topUp(ayse, "top-up-1", 10_000, "tok_test_card")).get("id").asString();
        // Said to be complete, but nothing is booked behind it.
        payments.set(payments.only().id(), "COMPLETED");
        webhook(payments.only().id());
        JsonNode view = read(fetch(ayse, "/api/requests/" + id));
        assertThat(view.get("status").asString()).isEqualTo("PENDING");
        assertThat(view.get("reason").asString()).isEqualTo("capture_not_booked");
        assertThat(balance(ayse)).isZero();
    }

    @Test
    void aRealCardNumberCannotBeEntered() throws Exception {
        Person ayse = signUp("Ayse");
        assertThat(topUp(ayse, "pan", 10_000, "4111111111111111").getStatus()).isEqualTo(400);
        assertThat(payments.starts).isZero();
        assertThat(read(fetch(ayse, "/api/cards"))).hasSize(6);
    }
}
