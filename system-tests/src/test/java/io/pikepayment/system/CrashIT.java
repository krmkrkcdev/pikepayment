package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The claim of the project in one test: both services are killed and the broker is restarted while the provider loses
 * answers, and still nobody is charged twice, no payment stays open, and the books of all three parties agree.
 */
class CrashIT {

    private static final int PAYMENTS = 400;
    private static final int CLIENTS = 20;
    private static final String FAULTS = """
            {"latencyMillis": 20, "percent": {"LOST_REQUEST": 5, "LOST_RESPONSE": 10, "LATE_PROCESSING": 5,
             "ERROR_BEFORE": 5, "ERROR_AFTER": 5, "DUPLICATE_RESPONSE": 5, "DECLINE": 5}}""";

    private static final String OPEN = """
            SELECT count(*) FROM payment WHERE status NOT IN ('COMPLETED', 'DECLINED', 'FAILED', 'VOIDED', 'MANUAL_REVIEW')""";

    private static final String OPEN_REFUNDS = """
            SELECT count(*) FROM refund WHERE status NOT IN ('COMPLETED', 'REJECTED', 'FAILED', 'MANUAL_REVIEW')""";

    private static final int REFUNDS = 100;

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    @Test
    void killingTheServiceNeverChargesACustomerTwice() throws Exception {
        try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");
             PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            Startables.deepStart(postgres, rabbit).join();
            String database = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
            int paymentPort = ServiceProcess.freePort();
            int providerPort = ServiceProcess.freePort();
            String[] broker = {"--spring.rabbitmq.host=" + rabbit.getHost(), "--spring.rabbitmq.port=" + rabbit.getAmqpPort(),
                    "--spring.rabbitmq.username=" + rabbit.getAdminUsername(), "--spring.rabbitmq.password=" + rabbit.getAdminPassword()};
            try (ServiceProcess provider = new ServiceProcess("provider-simulator", providerPort,
                         "--spring.datasource.url=" + database + "provider", "--simulator.hang=600ms", "--simulator.late-delay=1s",
                         "--simulator.callback-url=http://localhost:" + paymentPort + "/provider/callbacks");
                 ServiceProcess ledger = new ServiceProcess("ledger-service", ServiceProcess.freePort(),
                         with(broker, "--spring.datasource.url=" + database + "ledger"));
                 ServiceProcess payment = new ServiceProcess("payment-service", paymentPort, with(broker,
                         "--spring.datasource.url=" + database + "payments",
                         "--payment.provider.base-url=http://localhost:" + providerPort, "--payment.provider.read-timeout=400ms",
                         "--payment.provider.request-validity=2s", "--payment.provider.clock-margin=1s",
                         "--payment.recovery.poll-interval=200ms", "--payment.recovery.first-check=200ms",
                         "--payment.recovery.max-check-interval=1s"))) {
                provider.start();
                payment.start();
                ledger.start();
                provider.awaitReady();
                ledger.awaitReady();
                payment.awaitReady();
                post(provider, "/admin/faults", FAULTS);
                String apiKey = json.readTree(post(payment, "/admin/merchants",
                        "{\"name\":\"Crash\",\"commissionBps\":250,\"commissionFixed\":25}", "X-Admin-Token", "dev-admin-token")).get("apiKey").asString();

                payUnderFire(payment, apiKey, List.of(
                        () -> restart(payment), () -> restart(ledger), () -> restart(rabbit), () -> restart(payment), () -> restart(ledger)));

                try (Connection payments = DriverManager.getConnection(database + "payments", "postgres", postgres.getPassword());
                     Connection books = DriverManager.getConnection(database + "ledger", "postgres", postgres.getPassword())) {
                    awaitNone(payments, OPEN);
                    verify(payments, books, json.readTree(get(provider, "/admin/audit")));

                    refundUnderFire(payment, apiKey, payments, List.of(() -> restart(ledger), () -> restart(payment)));
                    awaitNone(payments, OPEN_REFUNDS);
                    verifyRefunds(payments, books, json.readTree(get(provider, "/admin/audit")));
                }
            }
        }
    }

    @FunctionalInterface
    private interface Disaster {
        void strike() throws Exception;
    }

    private static void restart(ServiceProcess service) throws Exception {
        service.kill();
        service.start().awaitReady();
    }

    private static void restart(RabbitMQContainer rabbit) throws Exception {
        rabbit.execInContainer("rabbitmqctl", "stop_app");
        assertThat(rabbit.execInContainer("rabbitmqctl", "start_app").getExitCode()).isZero();
    }

    private static String[] with(String[] common, String... own) {
        return Stream.concat(Arrays.stream(common), Arrays.stream(own)).toArray(String[]::new);
    }

    private void payUnderFire(ServiceProcess payment, String apiKey, List<Disaster> disasters) throws Exception {
        AtomicInteger next = new AtomicInteger();
        AtomicInteger answered = new AtomicInteger();
        List<Future<?>> clients = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(CLIENTS)) {
            for (int c = 0; c < CLIENTS; c++) {
                clients.add(threads.submit(() -> {
                    for (int i = next.getAndIncrement(); i < PAYMENTS; i = next.getAndIncrement()) {
                        payUntilAnswered(payment, apiKey, "order-" + i);
                        answered.incrementAndGet();
                    }
                    return null;
                }));
            }
            for (int d = 0; d < disasters.size(); d++) {
                while (answered.get() < PAYMENTS * (d + 1) / (disasters.size() + 1)) {
                    Thread.sleep(5);
                }
                disasters.get(d).strike();
            }
            for (Future<?> client : clients) {
                client.get();
            }
        }
    }

    /** What a careful client does: after any doubt, repeat the request with the same key. */
    private void payUntilAnswered(ServiceProcess payment, String apiKey, String key) throws InterruptedException {
        sendUntilAnswered(payment, "/v1/payments", apiKey, key, "{\"amount\":10000,\"currency\":\"TRY\",\"cardToken\":\"tok_ok\"}");
    }

    private void sendUntilAnswered(ServiceProcess payment, String path, String apiKey, String key, String body) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(payment.uri(path)).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        while (true) {
            try {
                int status = http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
                if (status == 201 || status == 202) {
                    return;
                }
                assertThat(status).isGreaterThanOrEqualTo(500);
            } catch (IOException serviceIsDown) {
                // repeat
            }
            Thread.sleep(100);
        }
    }

    private void refundUnderFire(ServiceProcess payment, String apiKey, Connection payments, List<Disaster> disasters) throws Exception {
        List<String> ids = new ArrayList<>();
        try (ResultSet rs = payments.createStatement().executeQuery(
                "SELECT id FROM payment WHERE status = 'COMPLETED' ORDER BY id LIMIT " + REFUNDS)) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
        }
        assertThat(ids).hasSize(REFUNDS);
        AtomicInteger answered = new AtomicInteger();
        try (ExecutorService threads = Executors.newFixedThreadPool(CLIENTS)) {
            List<Future<?>> clients = new ArrayList<>();
            for (String id : ids) {
                clients.add(threads.submit(() -> {
                    sendUntilAnswered(payment, "/v1/payments/" + id + "/refunds", apiKey, "refund-" + id, "{\"amount\":4000}");
                    answered.incrementAndGet();
                    return null;
                }));
            }
            for (int d = 0; d < disasters.size(); d++) {
                while (answered.get() < REFUNDS * (d + 1) / (disasters.size() + 1)) {
                    Thread.sleep(5);
                }
                disasters.get(d).strike();
            }
            for (Future<?> client : clients) {
                client.get();
            }
        }
    }

    private static void verifyRefunds(Connection payments, Connection books, JsonNode audit) throws SQLException {
        System.out.println("after refunds, provider: " + audit);
        long completed = number(payments, "SELECT count(*) FROM refund WHERE status = 'COMPLETED'");
        assertThat(number(payments, "SELECT count(*) FROM refund")).isEqualTo(REFUNDS);
        assertThat(completed).isPositive();
        assertThat(audit.get("duplicates").asLong()).as("customers refunded twice").isZero();
        assertThat(audit.get("approvedRefunds").asLong()).isEqualTo(completed);
        assertThat(audit.get("refundedAmount").asLong()).isEqualTo(completed * 4_000);
        assertThat(number(books, """
                SELECT count(*) FROM journal_entry WHERE kind = 'REFUND'""")).isEqualTo(completed);
        assertThat(number(books, "SELECT sum(CASE direction WHEN 'D' THEN amount ELSE -amount END) FROM posting")).isZero();
    }

    private static void awaitNone(Connection payments, String open) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (number(payments, open) > 0) {
            assertThat(System.nanoTime()).as("payments: %s", byStatus(payments)).isLessThan(deadline);
            Thread.sleep(200);
        }
    }

    private static void verify(Connection payments, Connection books, JsonNode audit) throws SQLException {
        Map<String, Long> byStatus = byStatus(payments);
        System.out.println("payments: " + byStatus + ", provider: " + audit);

        assertThat(number(payments, "SELECT count(*) FROM payment")).isEqualTo(PAYMENTS);
        assertThat(byStatus.keySet()).isSubsetOf("COMPLETED", "DECLINED", "FAILED", "VOIDED", "MANUAL_REVIEW");
        assertThat(audit.get("duplicates").asLong()).as("customers charged twice").isZero();
        // Both sides agree on every single capture, not only on the total.
        assertThat(audit.get("approvedCaptures").asLong()).isEqualTo(byStatus.get("COMPLETED"));
        assertThat(audit.get("capturedAmount").asLong())
                .isEqualTo(number(payments, "SELECT sum(amount) FROM payment WHERE status = 'COMPLETED'"));
        assertThat(number(books, "SELECT count(*) FROM journal_entry")).as("ledger entries").isEqualTo(byStatus.get("COMPLETED"));
        assertThat(number(books, """
                SELECT coalesce(sum(b.balance), 0) FROM account_balance b JOIN account a ON a.id = b.account_id
                WHERE a.type = 'PROVIDER_RECEIVABLE'""")).isEqualTo(audit.get("capturedAmount").asLong());
        assertThat(number(books, "SELECT sum(CASE direction WHEN 'D' THEN amount ELSE -amount END) FROM posting")).isZero();
        // The test proves something only if the kills really interrupted work.
        assertThat(number(payments, "SELECT count(*) FROM provider_operation WHERE checks > 0")).isPositive();
    }

    private static Map<String, Long> byStatus(Connection c) throws SQLException {
        Map<String, Long> result = new TreeMap<>();
        try (ResultSet rs = c.createStatement().executeQuery("SELECT status, count(*) FROM payment GROUP BY status")) {
            while (rs.next()) {
                result.put(rs.getString(1), rs.getLong(2));
            }
        }
        return result;
    }

    private static long number(Connection c, String sql) throws SQLException {
        try (ResultSet rs = c.createStatement().executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String post(ServiceProcess service, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(service.uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return send(request.build());
    }

    private String get(ServiceProcess service, String path) throws Exception {
        return send(HttpRequest.newBuilder(service.uri(path)).build());
    }

    private String send(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", request.uri(), response.body()).isBetween(200, 299);
        return response.body();
    }
}
