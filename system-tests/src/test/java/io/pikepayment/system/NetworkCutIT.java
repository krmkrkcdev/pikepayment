package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.system.Merchant.Disaster;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The network to the provider fails while customers pay, once even together with the service. Covers authorizations
 * only, so it needs no message broker; {@link CrashIT} covers the whole way to the ledger.
 */
class NetworkCutIT {

    private static final int PAYMENTS = 400;

    @Test
    void aLostNetworkNeverAuthorizesTwice() throws Exception {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            postgres.start();
            String database = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
            int providerPort = ServiceProcess.freePort();
            try (NetworkProxy network = new NetworkProxy("localhost", providerPort);
                 ServiceProcess provider = new ServiceProcess("provider-simulator", providerPort, "--spring.datasource.url=" + database + "provider");
                 ServiceProcess payment = new ServiceProcess("payment-service", ServiceProcess.freePort(),
                         "--spring.datasource.url=" + database + "payments", "--spring.rabbitmq.port=" + ServiceProcess.freePort(),
                         "--payment.provider.base-url=http://localhost:" + network.port(), "--payment.provider.read-timeout=400ms",
                         "--payment.provider.request-validity=2s", "--payment.provider.clock-margin=1s",
                         "--payment.recovery.poll-interval=200ms", "--payment.recovery.first-check=200ms",
                         "--payment.recovery.max-check-interval=1s")) {
                provider.start();
                payment.start();
                provider.awaitReady();
                payment.awaitReady();
                Merchant.post(provider, "/admin/faults", "{\"latencyMillis\": 50, \"percent\": {}}");
                Merchant merchant = new Merchant(payment);

                Disaster cut = () -> {
                    network.cut();
                    Thread.sleep(1_000);
                    network.heal();
                };
                Disaster cutAndCrash = () -> {
                    network.cut();
                    Thread.sleep(100);
                    payment.kill();
                    payment.start().awaitReady();
                    network.heal();
                };
                Merchant.underFire(PAYMENTS, i -> merchant.sendUntilAnswered("/v1/payments", "order-" + i,
                        "{\"amount\":10000,\"currency\":\"TRY\",\"cardToken\":\"tok_ok\",\"autoCapture\":false}"), List.of(cut, cutAndCrash, cut));

                try (Connection payments = DriverManager.getConnection(database + "payments", "postgres", postgres.getPassword())) {
                    awaitResolved(payments);
                    Map<String, Long> byStatus = byStatus(payments);
                    JsonNode audit = new JsonMapper().readTree(Merchant.get(provider, "/admin/audit"));
                    long asked = number(payments, "SELECT count(*) FROM provider_operation WHERE checks > 0");
                    System.out.println("network cut: " + byStatus + ", resolved by asking: " + asked + ", provider: " + audit);

                    assertThat(audit.get("duplicates").asLong()).as("cards authorized twice").isZero();
                    assertThat(byStatus.keySet()).isSubsetOf("AUTHORIZED", "FAILED");
                    assertThat(byStatus.values().stream().mapToLong(n -> n).sum()).isEqualTo(PAYMENTS);
                    assertThat(audit.get("approvedAuthorizations").asLong()).isEqualTo(byStatus.get("AUTHORIZED"));
                    // The test proves something only if the cuts really left payments in doubt.
                    assertThat(asked).isPositive();
                }
            }
        }
    }

    private static void awaitResolved(Connection payments) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (number(payments, "SELECT count(*) FROM payment WHERE status IN ('AUTHORIZING', 'AUTHORIZATION_UNKNOWN')") > 0) {
            assertThat(System.nanoTime()).as("payments: %s", byStatus(payments)).isLessThan(deadline);
            Thread.sleep(200);
        }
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
}
