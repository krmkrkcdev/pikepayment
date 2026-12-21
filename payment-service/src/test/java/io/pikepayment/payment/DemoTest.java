package io.pikepayment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.LedgerEvent;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.ledger.LedgerClient.Entry;
import io.pikepayment.payment.ledger.LedgerClient.Line;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

class DemoTest extends PaymentTest {

    @Test
    void thePageIsServedWithoutALogin() {
        MvcTestResult page = http.get().uri("/demo").exchange();
        assertThat(page).hasStatusOk();
        assertThat(text(page)).contains("Payment journey");
        assertThat(http.get().uri("/demo/scenarios").exchange()).bodyJson().extractingPath("$[0].name").isEqualTo("NORMAL");
    }

    @Test
    void aDemoPaymentCanBeFollowedThroughEveryBook() throws InterruptedException {
        UUID id = start("NORMAL");
        waitWhile(id, PaymentStatus.AUTHORIZING);
        deliverMessages();
        ledgerReports(LedgerEvent.newBuilder().setCapturePosted(CapturePosted.newBuilder().setPaymentId(id.toString())).build());
        ledger.entries = List.of(new Entry("capture:x", "CAPTURE", Instant.now(), List.of(
                new Line("PROVIDER_RECEIVABLE", "D", 10_000, "TRY"), new Line("MERCHANT_PAYABLE", "C", 9_725, "TRY"),
                new Line("COMMISSION_REVENUE", "C", 275, "TRY"))));

        JsonNode journey = journey(id);

        assertThat(journey.get("payment").get("status").asString()).isEqualTo("COMPLETED");
        assertThat(journey.get("payment").get("commission").asLong()).isEqualTo(275);
        assertThat(journey.get("transitions").valueStream().map(t -> t.get("to").asString()))
                .containsExactly("AUTHORIZING", "AUTHORIZED", "CAPTURING", "CAPTURED", "COMPLETED");
        assertThat(journey.get("operations").valueStream().map(o -> o.get("type").asString())).containsExactly("AUTHORIZE", "CAPTURE");
        assertThat(journey.get("provider").valueStream().map(m -> m.get("type").asString())).containsExactly("AUTHORIZE", "CAPTURE");
        assertThat(journey.get("settled").asBoolean()).isTrue();
        assertThat(journey.get("checks").valueStream().map(c -> c.get("result").asString())).containsOnly("OK").hasSize(4);
    }

    @Test
    void aLedgerThatDoesNotAnswerIsShownAsUnknownNotAsAFailure() throws InterruptedException {
        UUID id = start("NORMAL");
        waitWhile(id, PaymentStatus.AUTHORIZING);
        ledger.answer = io.pikepayment.payment.ledger.LedgerClient.Result.NO_ANSWER;

        JsonNode journey = journey(id);

        assertThat(journey.get("ledger").isNull()).isTrue();
        assertThat(journey.get("checks").valueStream().filter(c -> c.get("result").asString().equals("UNKNOWN"))).hasSize(2);
    }

    @Test
    void theRefundButtonUsesTheRealRefundRules() throws InterruptedException {
        UUID id = start("NORMAL");
        waitWhile(id, PaymentStatus.AUTHORIZING);
        assertThat(http.post().uri("/demo/payments/{id}/refunds", id).exchange()).hasStatus(409);
    }

    @Test
    void onlyDemoPaymentsAreShown() {
        UUID someoneElses = completedPayment(1_000);
        assertThat(http.get().uri("/demo/payments/{id}", someoneElses).exchange()).hasStatus(404);
        assertThat(http.post().uri("/demo/payments").contentType(MediaType.APPLICATION_JSON).content("{\"scenario\":\"NOPE\"}").exchange())
                .hasStatus(400);
    }

    private UUID start(String scenario) {
        MvcTestResult started = http.post().uri("/demo/payments").contentType(MediaType.APPLICATION_JSON)
                .content("{\"scenario\":\"" + scenario + "\"}").exchange();
        assertThat(started).hasStatus(202);
        return UUID.fromString(json.readTree(text(started)).get("id").asString());
    }

    private JsonNode journey(UUID id) {
        MvcTestResult result = http.get().uri("/demo/payments/{id}", id).exchange();
        assertThat(result).hasStatusOk();
        return json.readTree(text(result));
    }

    /** The demo runs the payment in the background, as a merchant's request would run. */
    private void waitWhile(UUID id, PaymentStatus status) throws InterruptedException {
        for (int i = 0; i < 200 && status(id) == status; i++) {
            Thread.sleep(25);
        }
        assertThat(status(id)).isNotEqualTo(status);
    }
}
