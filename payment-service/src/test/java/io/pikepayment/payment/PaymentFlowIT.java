package io.pikepayment.payment;

import static io.pikepayment.payment.domain.OperationType.AUTHORIZE;
import static io.pikepayment.payment.domain.OperationType.CAPTURE;
import static io.pikepayment.payment.domain.OperationType.VOID;
import static io.pikepayment.payment.domain.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.payment.domain.OperationType;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.messaging.SagaMessages;
import io.pikepayment.payment.store.Operation;
import io.pikepayment.payment.store.PaymentStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/** Recovery is called by hand and time is moved by hand, so every interleaving here is exact. */
@SpringBootTest(properties = {"payment.recovery.enabled=false", "messaging.relay-enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false"})
@AutoConfigureMockMvc
@Import(PaymentFlowIT.Fakes.class)
class PaymentFlowIT {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("postgres")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/payments");
    }

    static class MutableClock extends Clock {
        private volatile Instant now = Instant.now();

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }

        @Bean
        @Primary
        ScriptedProvider scriptedProvider() {
            return new ScriptedProvider();
        }
    }

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JsonMapper json;
    @Autowired
    ScriptedProvider provider;
    @Autowired
    MutableClock clock;
    @Autowired
    Recovery recovery;
    @Autowired
    Operations operations;
    @Autowired
    PaymentStore store;
    @Autowired
    SagaMessages saga;
    @Autowired
    JdbcTemplate jdbc;

    private MockMvcTester http;
    private String apiKey;

    @BeforeEach
    void newMerchant() {
        provider.reset();
        while (deliverMessages() > 0) {
            // The tests share one database: finish what the previous test has left behind.
        }
        jdbc.update("DELETE FROM outbox");
        provider.reset();
        http = MockMvcTester.create(mockMvc);
        apiKey = createMerchant();
    }

    // --- the normal path

    @Test
    void anApprovedPaymentIsCapturedAutomatically() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        assertThat(status(id)).isEqualTo(CAPTURING);
        deliverMessages();
        assertThat(status(id)).isEqualTo(CAPTURED);
        assertThat(provider.sent).extracting(Operation::type).containsExactly(AUTHORIZE, CAPTURE);
    }

    @Test
    void aMerchantCanCaptureOrVoidByHandAndRepeatTheCall() {
        UUID captured = idOf(create("a", body(10_000, "tok_ok", false)), 201);
        UUID voided = idOf(create("b", body(10_000, "tok_ok", false)), 201);
        for (int i = 0; i < 2; i++) {
            assertThat(post("/v1/payments/" + captured + "/capture")).hasStatus(202);
            assertThat(post("/v1/payments/" + voided + "/void")).hasStatus(202);
            deliverMessages();
        }
        assertThat(status(captured)).isEqualTo(CAPTURED);
        assertThat(status(voided)).isEqualTo(VOIDED);
        assertThat(provider.sent(CAPTURE)).isEqualTo(1);
        assertThat(provider.sent(VOID)).isEqualTo(1);
        assertThat(post("/v1/payments/" + captured + "/void")).hasStatus(409);
    }

    @Test
    void aDeclinedCaptureIsCompensatedWithAVoid() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        provider.onSend = o -> o.type() == CAPTURE ? new Outcome.Declined(UUID.randomUUID(), "no", Instant.now()) : provider.approve(o);
        deliverMessages();
        assertThat(status(id)).isEqualTo(VOIDING);
        deliverMessages();
        assertThat(status(id)).isEqualTo(VOIDED);
    }

    // --- unknown outcomes

    @Test
    void aLostAnswerIsResolvedByAskingNotByChargingAgain() {
        provider.onSend = o -> {
            provider.approve(o);
            return new Outcome.Unknown("timeout");
        };
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 202);
        assertThat(status(id)).isEqualTo(AUTHORIZATION_UNKNOWN);
        clock.advance(Duration.ofSeconds(2));
        recovery.resolveOverdue();
        assertThat(status(id)).isEqualTo(AUTHORIZED);
        assertThat(provider.sent(AUTHORIZE)).isEqualTo(1);
    }

    @Test
    void notFoundIsNotAnAnswerWhileTheRequestMayStillBeOnItsWay() {
        provider.onSend = o -> new Outcome.Unknown("timeout");
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 202);
        Operation late = provider.last();

        clock.advance(Duration.ofSeconds(9));
        recovery.resolveOverdue();
        assertThat(status(id)).isEqualTo(AUTHORIZATION_UNKNOWN);

        provider.approve(late); // the slow request arrives at last
        clock.advance(Duration.ofSeconds(30));
        recovery.resolveOverdue();
        assertThat(status(id)).isEqualTo(AUTHORIZED);
    }

    @Test
    void anAuthorizationThatNeverArrivedFailsAndIsNotSentAgain() {
        provider.onSend = o -> new Outcome.Unknown("timeout");
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 202);
        clock.advance(Duration.ofSeconds(16)); // validity 10 s + margin 5 s
        recovery.resolveOverdue();
        deliverMessages();
        assertThat(status(id)).isEqualTo(FAILED);
        assertThat(provider.sent).hasSize(1);
    }

    @Test
    void aCaptureThatNeverArrivedIsSentAgainAsANewOperation() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        provider.onSend = o -> new Outcome.Unknown("timeout");
        deliverMessages();
        assertThat(status(id)).isEqualTo(CAPTURE_UNKNOWN);
        UUID first = provider.last().id();

        clock.advance(Duration.ofSeconds(16));
        recovery.resolveOverdue();
        provider.onSend = provider::approve;
        deliverMessages();
        assertThat(status(id)).isEqualTo(CAPTURED);
        assertThat(provider.last().id()).isNotEqualTo(first);
        assertThat(provider.last().attempt()).isEqualTo(2);
    }

    @Test
    void aProviderThatStaysDownLeadsToManualReviewAndAnOperatorCanAskAgain() {
        provider.onSend = o -> {
            provider.approve(o);
            return new Outcome.Unknown("timeout");
        };
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 202);
        provider.reachable = false;
        clock.advance(Duration.ofHours(25));
        recovery.resolveOverdue();
        assertThat(status(id)).isEqualTo(MANUAL_REVIEW);

        provider.reachable = true;
        assertThat(http.post().uri("/admin/payments/" + id + "/recheck").header("X-Admin-Token", "dev-admin-token")).hasStatusOk();
        recovery.resolveOverdue();
        assertThat(status(id)).isEqualTo(AUTHORIZED);
    }

    @Test
    void aProcessThatDiesDuringTheCallIsTheSameAsATimeout() {
        provider.onSend = o -> {
            provider.approve(o);
            throw new IllegalStateException("simulated crash after the provider was called");
        };
        assertThat(create("key", body(10_000, "tok_ok", false))).hasFailed();
        Operation operation = provider.last();
        assertThat(status(operation.paymentId())).isEqualTo(AUTHORIZING);

        // The client repeats its request: it gets the same payment, and nothing is sent.
        assertThat(idOf(create("key", body(10_000, "tok_ok", false)), 202)).isEqualTo(operation.paymentId());
        clock.advance(Duration.ofSeconds(4));
        recovery.resolveOverdue();
        assertThat(status(operation.paymentId())).isEqualTo(AUTHORIZED);
        assertThat(provider.sent).hasSize(1);
    }

    // --- duplicates and races

    @Test
    void repeatedAndLateResultsChangeNothing() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 201);
        UUID operation = provider.last().id();
        operations.settle(operation, provider.books.get(operation));
        operations.settle(operation, new Outcome.Unknown("late timeout"));
        operations.settle(operation, new Outcome.Declined(UUID.randomUUID(), "no", Instant.now()));
        assertThat(status(id)).isEqualTo(AUTHORIZED);
    }

    @Test
    void theSameKeyReturnsTheFirstAnswerWordForWord() {
        MvcTestResult first = create("key", body(10_000, "tok_ok", true));
        deliverMessages();
        MvcTestResult second = create("key", "{\"cardToken\":\"tok_ok\", \"currency\":\"TRY\", \"amount\":10000}");
        assertThat(text(second)).isEqualTo(text(first));
        assertThat(second).hasStatus(201).hasHeader("Idempotent-Replayed", "true");
        assertThat(provider.sent(AUTHORIZE)).isEqualTo(1);
    }

    @Test
    void theSameKeyWithAnotherBodyIsRejected() {
        create("key", body(10_000, "tok_ok", true));
        assertThat(create("key", body(10_001, "tok_ok", true))).hasStatus(422);
        assertThat(provider.sent(AUTHORIZE)).isEqualTo(1);
    }

    @Test
    void sixteenSimultaneousRequestsWithOneKeyChargeOnce() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        provider.onSend = o -> {
            await(release); // keeps the first request open while the others arrive
            return provider.approve(o);
        };
        CyclicBarrier start = new CyclicBarrier(16);
        CountDownLatch answered = new CountDownLatch(15);
        List<Callable<UUID>> calls = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            calls.add(() -> {
                start.await();
                UUID id = UUID.fromString(json.readTree(text(create("key", body(10_000, "tok_ok", false)))).get("id").asString());
                answered.countDown();
                return id;
            });
        }
        try (ExecutorService threads = Executors.newFixedThreadPool(16)) {
            List<Future<UUID>> results = calls.stream().map(threads::submit).toList();
            // 15 must be answered while the first one still waits for the provider.
            boolean othersAnswered = answered.await(20, TimeUnit.SECONDS);
            release.countDown();
            assertThat(othersAnswered).isTrue();
            assertThat(results.stream().map(PaymentFlowIT::get).distinct()).hasSize(1);
        }
        assertThat(provider.sent).hasSize(1);
    }

    @Test
    void twoInstancesNeverSendTheSameOperation() throws Exception {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        UUID operation = jdbc.queryForObject("SELECT id FROM provider_operation WHERE payment_id = ? AND type = 'CAPTURE'", UUID.class, id);
        CyclicBarrier start = new CyclicBarrier(8);
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<Callable<Void>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                calls.add(() -> {
                    start.await();
                    operations.execute(operation);
                    return null;
                });
            }
            for (Future<Void> f : threads.invokeAll(calls)) {
                f.get();
            }
        }
        assertThat(provider.sent(CAPTURE)).isEqualTo(1);
        assertThat(status(id)).isEqualTo(CAPTURED);
    }

    // --- access and input

    @Test
    void merchantsCannotSeeEachOther() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 201);
        apiKey = createMerchant();
        assertThat(http.get().uri("/v1/payments/" + id).header("Authorization", "Bearer " + apiKey)).hasStatus(404);
        assertThat(post("/v1/payments/" + id + "/capture")).hasStatus(404);
        // Keys belong to a merchant, so the same text is a new key here.
        assertThat(idOf(create("key", body(10_000, "tok_ok", false)), 201)).isNotEqualTo(id);
    }

    @Test
    void requestsWithoutCredentialsAreRejected() {
        assertThat(http.get().uri("/v1/payments/" + UUID.randomUUID())).hasStatus(401);
        assertThat(http.get().uri("/v1/payments/" + UUID.randomUUID()).header("Authorization", "Bearer pp_wrong")).hasStatus(401);
        assertThat(http.post().uri("/admin/merchants").header("X-Admin-Token", "wrong").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).hasStatus(401);
        // Another spelling of /admin must not get around the check either.
        assertThat(http.post().uri(java.net.URI.create("/%61dmin/merchants")).contentType(MediaType.APPLICATION_JSON).content("{}")).hasStatus(401);
        assertThat(http.post().uri("/provider/callbacks").header("X-Provider-Signature", "00").content("{}")).hasStatus(401);
    }

    @Test
    void invalidInputIsRejectedBeforeAnythingIsStored() {
        assertThat(create("a", body(0, "tok_ok", true))).hasStatus(400);
        assertThat(create("b", body(100, "4111111111111111", true))).hasStatus(400);
        assertThat(create("c", body(100, "tok_ok", true).replace("TRY", "GBP"))).hasStatus(400);
        assertThat(http.post().uri("/v1/payments").header("Authorization", "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON).content(body(100, "tok_ok", true))).hasStatus(400);
        assertThat(provider.sent).isEmpty();
    }

    // --- messages

    @Test
    void aCommandDeliveredTwiceIsExecutedOnce() throws Exception {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        byte[] command = jdbc.queryForObject("SELECT payload FROM outbox WHERE routing_key = 'payment.commands'", byte[].class);
        saga.executeOperation(command);
        saga.executeOperation(command);
        assertThat(provider.sent(CAPTURE)).isEqualTo(1);
        assertThat(status(id)).isEqualTo(CAPTURED);
    }

    @Test
    void aCaptureIsAnnouncedToTheLedgerOnceAndCompletedByItsAnswer() throws Exception {
        UUID id = idOf(create("key", body(10_000, "tok_ok", true)), 201);
        deliverMessages();
        List<byte[]> toLedger = jdbc.query("SELECT payload FROM outbox WHERE routing_key = 'ledger.commands'", (rs, n) -> rs.getBytes(1));
        assertThat(toLedger).hasSize(1);
        PostCapture command = PostCapture.parseFrom(toLedger.getFirst());
        assertThat(command.getPaymentId()).isEqualTo(id.toString());
        assertThat(command.getAmount()).isEqualTo(10_000);
        assertThat(command.getCommission()).isEqualTo(275);

        byte[] answer = CapturePosted.newBuilder().setPaymentId(id.toString()).setOperationId(command.getOperationId()).build().toByteArray();
        UUID messageId = UUID.randomUUID();
        saga.capturePosted(messageId, answer);
        saga.capturePosted(messageId, answer);
        assertThat(status(id)).isEqualTo(COMPLETED);
    }

    @Test
    void anAuthorizationWhoseProcessDiedBeforeSendingIsSentByRecovery() {
        UUID id = idOf(create("key", body(10_000, "tok_ok", false)), 201);
        // Back to the moment after planning: this is all that such a crash leaves behind.
        jdbc.update("UPDATE provider_operation SET status = 'PLANNED' WHERE payment_id = ?", id);
        jdbc.update("UPDATE payment SET status = 'AUTHORIZING' WHERE id = ?", id);
        provider.reset();
        assertThat(recovery.executeOrphans()).isZero(); // may still belong to a live request
        clock.advance(Duration.ofSeconds(6));
        assertThat(recovery.executeOrphans()).isEqualTo(1);
        assertThat(status(id)).isEqualTo(AUTHORIZED);
    }

    // --- helpers

    /** Plays the broker: hands every command in the outbox to its consumer. */
    private int deliverMessages() {
        List<Map.Entry<Long, byte[]>> commands = jdbc.query("SELECT seq, payload FROM outbox WHERE routing_key = 'payment.commands' ORDER BY seq",
                (rs, n) -> Map.entry(rs.getLong(1), rs.getBytes(2)));
        commands.forEach(c -> {
            try {
                saga.executeOperation(c.getValue());
            } catch (com.google.protobuf.InvalidProtocolBufferException e) {
                throw new IllegalStateException(e);
            }
            jdbc.update("DELETE FROM outbox WHERE seq = ?", c.getKey());
        });
        return commands.size();
    }

    private String createMerchant() {
        MvcTestResult result = http.post().uri("/admin/merchants").header("X-Admin-Token", "dev-admin-token")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Test\",\"commissionBps\":250,\"commissionFixed\":25}").exchange();
        assertThat(result).hasStatus(201);
        return json.readTree(text(result)).get("apiKey").asString();
    }

    private static String body(long amount, String token, boolean autoCapture) {
        return "{\"amount\":" + amount + ",\"currency\":\"TRY\",\"cardToken\":\"" + token + "\",\"autoCapture\":" + autoCapture + "}";
    }

    private MvcTestResult create(String key, String body) {
        return http.post().uri("/v1/payments").header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult post(String path) {
        return http.post().uri(path).header("Authorization", "Bearer " + apiKey).exchange();
    }

    private UUID idOf(MvcTestResult result, int expectedStatus) {
        assertThat(result).hasStatus(expectedStatus);
        return UUID.fromString(json.readTree(text(result)).get("id").asString());
    }

    private PaymentStatus status(UUID id) {
        return store.payment(id).orElseThrow().status();
    }

    private static String text(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <V> V get(Future<V> future) {
        try {
            return future.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
