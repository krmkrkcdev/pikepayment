package io.pikepayment.wallet;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.pikepayment.wallet.money.Retries;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Retries are run by hand and time is moved by hand, so every interleaving here is exact. */
@SpringBootTest(properties = {"wallet.retry.enabled=false", "wallet.password-hash-strength=4",
        "wallet.payment.merchant-id=" + WalletTest.WALLET_MERCHANT, "wallet.payment.webhook-secret=" + WalletTest.WEBHOOK_SECRET})
@AutoConfigureMockMvc
@Import(WalletTest.Fakes.class)
public abstract class WalletTest {

    static final String WALLET_MERCHANT = "6f1d3c1e-2a4b-4c5d-8e9f-0a1b2c3d4e5f";
    static final String WEBHOOK_SECRET = "whsec_test";

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("postgres")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/wallet.sql"), "/docker-entrypoint-initdb.d/wallet.sql");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/wallet");
    }

    public static class MutableClock extends Clock {
        private volatile Instant now = Instant.now();

        public void advance(Duration duration) {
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
        FakeLedger fakeLedger(MutableClock clock) {
            return new FakeLedger(clock);
        }

        @Bean
        @Primary
        FakePayments fakePayments() {
            return new FakePayments();
        }
    }

    /** A signed-up user and the cookie that their browser would send. */
    public record Person(UUID id, String email, Cookie session) {
    }

    @Autowired
    protected MockMvc mockMvc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected FakeLedger ledger;
    @Autowired
    protected FakePayments payments;
    @Autowired
    protected MutableClock clock;
    @Autowired
    protected Retries retries;
    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void resetLedger() {
        ledger.reset();
        payments.reset();
    }

    protected Person signUp(String name) throws Exception {
        String email = name.toLowerCase() + "-" + UUID.randomUUID() + "@example.com";
        MockHttpServletResponse response = mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("email", email, "name", name, "password", "correct horse battery"))))
                .andReturn().getResponse();
        if (response.getStatus() != 201) {
            throw new AssertionError("sign-up failed: " + response.getContentAsString());
        }
        return new Person(UUID.fromString(read(response).get("id").asString()), email, response.getCookie("pp_session"));
    }

    protected MockHttpServletResponse send(Person from, String key, Object body, String path) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        if (from != null) {
            request.cookie(from.session());
        }
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    protected MockHttpServletResponse fetch(Person who, String path) throws Exception {
        var request = get(path);
        if (who != null) {
            request.cookie(who.session());
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    protected long balance(Person who) throws Exception {
        return read(fetch(who, "/api/wallet")).get("balance").asLong();
    }

    protected JsonNode read(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
    }
}
