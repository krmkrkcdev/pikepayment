package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * The gRPC connection between the two real services. The broker is missing on purpose: a service must start without it,
 * and questions to the ledger must not depend on it.
 */
class LedgerCallIT {

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void theConnectionSurvivesARestartOfTheLedger() throws Exception {
        try (TraceCollector collector = new TraceCollector();
             PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            postgres.start();
            String database = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
            int grpcPort = ServiceProcess.freePort();
            // As in the cluster: the owner migrates in a step of its own, and the service runs without the owner's password.
            ServiceProcess.migrate("ledger-service", Map.of("LEDGER_DB_URL", database + "ledger", "LEDGER_DB_OWNER", "ledger_owner",
                    "LEDGER_DB_OWNER_PASSWORD", "ledger_owner"));
            String noBroker = "--spring.rabbitmq.port=" + ServiceProcess.freePort();
            String[] tracing = {"--OTLP_EXPORT=true", "--OTLP_ENDPOINT=" + collector.address()};
            try (ServiceProcess ledger = new ServiceProcess("ledger-service", ServiceProcess.freePort(), noBroker,
                         "--spring.datasource.url=" + database + "ledger", "--spring.flyway.enabled=false", "--LEDGER_DB_OWNER_PASSWORD=unknown", "--spring.grpc.server.port=" + grpcPort, tracing[0], tracing[1]);
                 ServiceProcess payment = new ServiceProcess("payment-service", ServiceProcess.freePort(), noBroker,
                         "--spring.datasource.url=" + database + "payments", "--payment.ledger.target=static://localhost:" + grpcPort, tracing[0], tracing[1])) {
                ledger.start();
                payment.start();
                ledger.awaitReady();
                payment.awaitReady();
                String created = send(HttpRequest.newBuilder(payment.uri("/admin/merchants")).header("X-Admin-Token", "dev-admin-token")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Call\",\"commissionBps\":250,\"commissionFixed\":25}"))).body();
                String apiKey = new JsonMapper().readTree(created).get("apiKey").asString();

                assertThat(balance(payment, apiKey).statusCode()).isEqualTo(200);
                assertThat(balance(payment, apiKey).body()).contains("\"available\":0");
                HttpResponse<String> payout = send(HttpRequest.newBuilder(payment.uri("/v1/payouts")).header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", "p1").header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":100,\"currency\":\"TRY\"}")));
                assertThat(payout.statusCode()).as("the ledger knows that there is no money").isEqualTo(409);

                ledger.kill();
                assertThat(balance(payment, apiKey).statusCode()).isEqualTo(503);

                ledger.start().awaitReady();
                long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
                while (balance(payment, apiKey).statusCode() != 200) {
                    assertThat(System.nanoTime()).as("the channel reconnects by itself").isLessThan(deadline);
                    Thread.sleep(200);
                }

                // One request, two services, one trace.
                String trace = "0af7651916cd43dd8448eb211c80319c";
                send(HttpRequest.newBuilder(payment.uri("/v1/balance")).header("Authorization", "Bearer " + apiKey)
                        .header("traceparent", "00-" + trace + "-b7ad6b7169203331-01"));
                while (!(collector.received("payment-service", trace) && collector.received("ledger-service", trace))) {
                    assertThat(System.nanoTime()).as("both services report the trace").isLessThan(deadline);
                    Thread.sleep(200);
                }
            }
        }
    }

    private HttpResponse<String> balance(ServiceProcess payment, String apiKey) throws Exception {
        return send(HttpRequest.newBuilder(payment.uri("/v1/balance")).header("Authorization", "Bearer " + apiKey));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
