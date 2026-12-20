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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The claim of the project in one test: the payment service is killed again and again while the provider loses
 * answers, and still nobody is charged twice and no payment stays open.
 */
class CrashIT {

    private static final int PAYMENTS = 400;
    private static final int CLIENTS = 20;
    private static final int KILLS = 3;
    private static final String FAULTS = """
            {"latencyMillis": 20, "percent": {"LOST_REQUEST": 5, "LOST_RESPONSE": 10, "LATE_PROCESSING": 5,
             "ERROR_BEFORE": 5, "ERROR_AFTER": 5, "DUPLICATE_RESPONSE": 5, "DECLINE": 5}}""";

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    @Test
    void killingTheServiceNeverChargesACustomerTwice() throws Exception {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            postgres.start();
            String database = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
            int paymentPort = ServiceProcess.freePort();
            int providerPort = ServiceProcess.freePort();
            try (ServiceProcess provider = new ServiceProcess("provider-simulator", providerPort,
                         "--spring.datasource.url=" + database + "provider", "--simulator.hang=600ms", "--simulator.late-delay=1s",
                         "--simulator.callback-url=http://localhost:" + paymentPort + "/provider/callbacks");
                 ServiceProcess payment = new ServiceProcess("payment-service", paymentPort,
                         "--spring.datasource.url=" + database + "payments",
                         "--payment.provider.base-url=http://localhost:" + providerPort, "--payment.provider.read-timeout=400ms",
                         "--payment.provider.request-validity=2s", "--payment.provider.clock-margin=1s",
                         "--payment.recovery.poll-interval=200ms", "--payment.recovery.first-check=200ms",
                         "--payment.recovery.max-check-interval=1s")) {
                provider.start();
                payment.start();
                provider.awaitReady();
                payment.awaitReady();
                post(provider, "/admin/faults", FAULTS);
                String apiKey = json.readTree(post(payment, "/admin/merchants",
                        "{\"name\":\"Crash\",\"commissionBps\":250,\"commissionFixed\":25}", "X-Admin-Token", "dev-admin-token")).get("apiKey").asString();

                payUnderFire(payment, apiKey);

                try (Connection payments = DriverManager.getConnection(database + "payments", "postgres", postgres.getPassword())) {
                    awaitNoOpenPayment(payments);
                    verify(payments, json.readTree(get(provider, "/admin/audit")));
                }
            }
        }
    }

    private void payUnderFire(ServiceProcess payment, String apiKey) throws Exception {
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
            for (int k = 1; k <= KILLS; k++) {
                while (answered.get() < PAYMENTS * k / (KILLS + 1)) {
                    Thread.sleep(5);
                }
                payment.kill();
                payment.start().awaitReady();
            }
            for (Future<?> client : clients) {
                client.get();
            }
        }
    }

    /** What a careful client does: after any doubt, repeat the request with the same key. */
    private void payUntilAnswered(ServiceProcess payment, String apiKey, String key) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(payment.uri("/v1/payments")).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":10000,\"currency\":\"TRY\",\"cardToken\":\"tok_ok\"}")).build();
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

    private static void awaitNoOpenPayment(Connection payments) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (number(payments, "SELECT count(*) FROM provider_operation WHERE status IN ('PLANNED', 'IN_FLIGHT')") > 0) {
            assertThat(System.nanoTime()).as("open payments: %s", byStatus(payments)).isLessThan(deadline);
            Thread.sleep(200);
        }
    }

    private static void verify(Connection payments, JsonNode audit) throws SQLException {
        Map<String, Long> byStatus = byStatus(payments);
        System.out.println("payments: " + byStatus + ", provider: " + audit);

        assertThat(number(payments, "SELECT count(*) FROM payment")).isEqualTo(PAYMENTS);
        assertThat(byStatus.keySet()).isSubsetOf("CAPTURED", "DECLINED", "FAILED", "VOIDED", "MANUAL_REVIEW");
        assertThat(audit.get("duplicates").asLong()).as("customers charged twice").isZero();
        // Both sides agree on every single capture, not only on the total.
        assertThat(audit.get("approvedCaptures").asLong()).isEqualTo(byStatus.get("CAPTURED"));
        assertThat(audit.get("capturedAmount").asLong())
                .isEqualTo(number(payments, "SELECT sum(amount) FROM payment WHERE status = 'CAPTURED'"));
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
