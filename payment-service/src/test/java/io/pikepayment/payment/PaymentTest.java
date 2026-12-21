package io.pikepayment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.LedgerCommand;
import io.pikepayment.contracts.messages.v1.LedgerEvent;
import io.pikepayment.payment.demo.ProviderBooksReader;
import io.pikepayment.payment.demo.ProviderBooksReader.Movement;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.messaging.SagaMessages;
import io.pikepayment.payment.store.Operation;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.store.RefundStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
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
        "spring.rabbitmq.listener.simple.auto-startup=false",
        // No broker: a test plays it by hand. Port 1 is never open, so a broker left running by the demo is not reached.
        "spring.rabbitmq.port=1",
        "payment.webhook.trusted-hosts=localhost", "payment.webhook.http-allowed=true", "payment.demo.enabled=true"})
@AutoConfigureMockMvc
@Import(PaymentTest.Fakes.class)
public abstract class PaymentTest {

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

        @Bean
        @Primary
        ScriptedLedger scriptedLedger() {
            return new ScriptedLedger();
        }

        /** The provider's books, as the scripted provider remembers them. */
        @Bean
        @Primary
        ProviderBooksReader scriptedProviderBooks(ScriptedProvider provider) {
            return paymentId -> Optional.of(provider.sent.stream().filter(o -> o.paymentId().equals(paymentId)).map(Operation::id).distinct()
                    .flatMap(id -> provider.sent.stream().filter(o -> o.id().equals(id)).findFirst().stream())
                    .flatMap(o -> switch (provider.books.get(o.id())) {
                        case Outcome.Approved a -> Stream.of(new Movement(o.type().name(), true, null, o.amount(), o.currency(), a.processedAt()));
                        case Outcome.Declined d -> Stream.of(new Movement(o.type().name(), false, d.code(), o.amount(), o.currency(), d.processedAt()));
                        case null, default -> Stream.<Movement>empty();
                    }).toList());
        }
    }

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JsonMapper json;
    @Autowired
    ScriptedProvider provider;
    @Autowired
    ScriptedLedger ledger;
    @Autowired
    MutableClock clock;
    @Autowired
    Recovery recovery;
    @Autowired
    Operations operations;
    @Autowired
    PaymentStore store;
    @Autowired
    RefundStore refunds;
    @Autowired
    SagaMessages saga;
    @Autowired
    JdbcTemplate jdbc;

    protected MockMvcTester http;
    protected String apiKey;

    @BeforeEach
    void newMerchant() {
        provider.reset();
        while (deliverMessages() > 0) {
            // The tests share one database: finish what the previous test has left behind.
        }
        jdbc.update("DELETE FROM outbox");
        provider.reset();
        ledger.reset();
        http = MockMvcTester.create(mockMvc);
        apiKey = createMerchant();
    }

    // --- helpers

    /** Plays the broker: hands every command in the outbox to its consumer. */
    int deliverMessages() {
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

    String createMerchant() {
        MvcTestResult result = http.post().uri("/admin/merchants").header("X-Admin-Token", "dev-admin-token")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Test\",\"commissionBps\":250,\"commissionFixed\":25}").exchange();
        assertThat(result).hasStatus(201);
        return json.readTree(text(result)).get("apiKey").asString();
    }

    /** A payment that has gone all the way: captured at the provider and booked in the ledger. */
    UUID completedPayment(long amount) {
        UUID id = idOf(create(UUID.randomUUID().toString(), body(amount, "tok_ok", true)), 201);
        deliverMessages();
        ledgerReports(LedgerEvent.newBuilder().setCapturePosted(CapturePosted.newBuilder().setPaymentId(id.toString())).build());
        assertThat(status(id)).isEqualTo(PaymentStatus.COMPLETED);
        jdbc.update("DELETE FROM outbox");
        return id;
    }

    void ledgerReports(LedgerEvent event) {
        try {
            saga.ledgerReported(UUID.randomUUID(), event.toByteArray());
        } catch (com.google.protobuf.InvalidProtocolBufferException e) {
            throw new IllegalStateException(e);
        }
    }

    List<LedgerCommand> commandsForTheLedger() {
        return jdbc.query("SELECT payload FROM outbox WHERE routing_key = 'ledger.commands' ORDER BY seq", (rs, n) -> {
            try {
                return LedgerCommand.parseFrom(rs.getBytes(1));
            } catch (com.google.protobuf.InvalidProtocolBufferException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    static String body(long amount, String token, boolean autoCapture) {
        return "{\"amount\":" + amount + ",\"currency\":\"TRY\",\"cardToken\":\"" + token + "\",\"autoCapture\":" + autoCapture + "}";
    }

    MvcTestResult create(String key, String body) {
        return http.post().uri("/v1/payments").header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    MvcTestResult post(String path) {
        return http.post().uri(path).header("Authorization", "Bearer " + apiKey).exchange();
    }

    UUID idOf(MvcTestResult result, int expectedStatus) {
        assertThat(result).hasStatus(expectedStatus);
        return UUID.fromString(json.readTree(text(result)).get("id").asString());
    }

    PaymentStatus status(UUID id) {
        return store.payment(id).orElseThrow().status();
    }

    static String text(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
