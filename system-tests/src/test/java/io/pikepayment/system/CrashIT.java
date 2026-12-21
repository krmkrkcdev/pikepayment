package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The claim of the project in one test: both services are killed, the broker is restarted and the network is cut while the
 * provider loses answers, and still nobody is charged twice, no payment stays open, and the books of all three parties agree.
 */
class CrashIT {

    private static final int PAYMENTS = 400;
    private static final String FAULTS = """
            {"latencyMillis": 20, "percent": {"LOST_REQUEST": 5, "LOST_RESPONSE": 10, "LATE_PROCESSING": 5,
             "ERROR_BEFORE": 5, "ERROR_AFTER": 5, "DUPLICATE_RESPONSE": 5, "DECLINE": 5}}""";

    private static final String OPEN = """
            SELECT count(*) FROM payment WHERE status NOT IN ('COMPLETED', 'DECLINED', 'FAILED', 'VOIDED', 'MANUAL_REVIEW')""";

    private static final String OPEN_REFUNDS = """
            SELECT count(*) FROM refund WHERE status NOT IN ('COMPLETED', 'REJECTED', 'FAILED', 'MANUAL_REVIEW')""";

    private static final int REFUNDS = 100;

    private final JsonMapper json = new JsonMapper();

    @Test
    void noDisasterChargesACustomerTwice() throws Exception {
        try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");
             PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            Startables.deepStart(postgres, rabbit).join();
            String database = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
            int paymentPort = ServiceProcess.freePort();
            int providerPort = ServiceProcess.freePort();
            NetworkProxy toBroker = new NetworkProxy(rabbit.getHost(), rabbit.getAmqpPort());
            NetworkProxy toProvider = new NetworkProxy("localhost", providerPort);
            String[] broker = {"--spring.rabbitmq.host=localhost", "--spring.rabbitmq.port=" + toBroker.port(), "--spring.rabbitmq.requested-heartbeat=2s",
                    "--spring.rabbitmq.username=" + rabbit.getAdminUsername(), "--spring.rabbitmq.password=" + rabbit.getAdminPassword()};
            try (toBroker; toProvider;
                 ServiceProcess provider = new ServiceProcess("provider-simulator", providerPort,
                         "--spring.datasource.url=" + database + "provider", "--simulator.hang=600ms", "--simulator.late-delay=1s",
                         "--simulator.callback-url=http://localhost:" + paymentPort + "/provider/callbacks");
                 ServiceProcess ledger = new ServiceProcess("ledger-service", ServiceProcess.freePort(),
                         with(broker, "--spring.datasource.url=" + database + "ledger"));
                 ServiceProcess payment = new ServiceProcess("payment-service", paymentPort, with(broker,
                         "--spring.datasource.url=" + database + "payments",
                         "--payment.provider.base-url=http://localhost:" + toProvider.port(), "--payment.provider.read-timeout=400ms",
                         "--payment.provider.request-validity=2s", "--payment.provider.clock-margin=1s",
                         "--payment.recovery.poll-interval=200ms", "--payment.recovery.first-check=200ms",
                         "--payment.recovery.max-check-interval=1s"))) {
                provider.start();
                payment.start();
                ledger.start();
                provider.awaitReady();
                ledger.awaitReady();
                payment.awaitReady();
                Merchant.post(provider, "/admin/faults", FAULTS);
                Merchant merchant = new Merchant(payment);

                Merchant.underFire(PAYMENTS, n -> merchant.sendUntilAnswered("/v1/payments", "order-" + n,
                        "{\"amount\":10000,\"currency\":\"TRY\",\"cardToken\":\"tok_ok\"}"), List.of(
                        () -> restart(payment), () -> interrupt(toProvider), () -> restart(ledger), () -> restart(rabbit),
                        () -> interrupt(toBroker), () -> restart(payment), () -> restart(ledger)));

                try (Connection payments = DriverManager.getConnection(database + "payments", "postgres", postgres.getPassword());
                     Connection books = DriverManager.getConnection(database + "ledger", "postgres", postgres.getPassword())) {
                    awaitNone(payments, OPEN);
                    try (Connection provided = DriverManager.getConnection(database + "provider", "postgres", postgres.getPassword())) {
                        explainManualReviews(payments, provided);
                        // Parked for a person, but no money moved: the customer was not charged.
                        assertThat(number(provided, """
                                SELECT count(*) FROM provider_transaction WHERE type = 'CAPTURE' AND approved
                                AND payment_ref IN (%s)""".formatted(idsIn(payments, "SELECT id FROM payment WHERE status = 'MANUAL_REVIEW'"))))
                                .as("captured payments in manual review").isZero();
                    }
                    verify(payments, books, json.readTree(Merchant.get(provider, "/admin/audit")));

                    List<String> ids = completedPayments(payments);
                    Merchant.underFire(REFUNDS, n -> merchant.sendUntilAnswered("/v1/payments/" + ids.get(n) + "/refunds", "refund-" + n,
                            "{\"amount\":4000}"), List.of(() -> restart(ledger), () -> restart(payment)));
                    awaitNone(payments, OPEN_REFUNDS);
                    verifyRefunds(payments, books, json.readTree(Merchant.get(provider, "/admin/audit")));
                }
            }
        }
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

    /** Long enough for every timeout on the way to expire. */
    private static void interrupt(NetworkProxy network) throws InterruptedException {
        network.cut();
        Thread.sleep(2_000);
        network.heal();
    }

    private static List<String> completedPayments(Connection payments) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (ResultSet rs = payments.createStatement().executeQuery(
                "SELECT id FROM payment WHERE status = 'COMPLETED' ORDER BY id LIMIT " + REFUNDS)) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
        }
        assertThat(ids).hasSize(REFUNDS);
        return ids;
    }

    private static void verifyRefunds(Connection payments, Connection books, JsonNode audit) throws SQLException {
        System.out.println("after refunds, provider: " + audit);
        print("refunds", payments, "SELECT status, status_reason, count(*) FROM refund GROUP BY 1, 2 ORDER BY 3 DESC");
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

    /** A payment that waits for a person is not a failure of the test, but its story belongs in the output. */
    private static void explainManualReviews(Connection payments, Connection provider) throws SQLException {
        try (ResultSet parked = payments.createStatement().executeQuery("SELECT id FROM payment WHERE status = 'MANUAL_REVIEW'")) {
            while (parked.next()) {
                String id = parked.getString(1);
                System.out.println("manual review " + id);
                print("  transition", payments, """
                        SELECT from_status, to_status, reason FROM payment_transition WHERE payment_id = '%s' ORDER BY id""".formatted(id));
                print("  operation", payments, """
                        SELECT type, attempt, status, checks, decline_code FROM provider_operation WHERE payment_id = '%s'
                        ORDER BY created_at""".formatted(id));
                print("  at provider", provider, """
                        SELECT type, approved, decline_code FROM provider_transaction WHERE payment_ref = '%s'
                        ORDER BY processed_at""".formatted(id));
            }
        }
    }

    private static String idsIn(Connection c, String sql) throws SQLException {
        List<String> ids = new ArrayList<>(List.of("NULL"));
        try (ResultSet rs = c.createStatement().executeQuery(sql)) {
            while (rs.next()) {
                ids.add("'" + rs.getString(1) + "'");
            }
        }
        return String.join(", ", ids);
    }

    private static void print(String label, Connection c, String sql) throws SQLException {
        try (ResultSet rs = c.createStatement().executeQuery(sql)) {
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                StringBuilder line = new StringBuilder(label);
                for (int i = 1; i <= columns; i++) {
                    line.append(' ').append(rs.getString(i));
                }
                System.out.println(line);
            }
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
