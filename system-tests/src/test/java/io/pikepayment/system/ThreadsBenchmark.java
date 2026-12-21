package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * Virtual threads against the classic pool of 200 threads, with a provider that needs a second to answer. Nothing but
 * {@code spring.threads.virtual.enabled} differs.
 *
 * <p>Not part of the build. Run it alone: {@code ./mvnw -pl system-tests verify -Dit.test=ThreadsBenchmark}
 */
class ThreadsBenchmark {

    private static final int SECONDS = Integer.getInteger("benchmark.seconds", 30);
    private static final int ROUNDS = Integer.getInteger("benchmark.rounds", 2);
    private static final Path RESULTS = Path.of("target/threads");

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @Timeout(1200)
    void authorizations() throws Exception {
        Files.createDirectories(RESULTS);
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            postgres.start();
            String database = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
            int providerPort = ServiceProcess.freePort();
            try (ServiceProcess provider = new ServiceProcess("provider-simulator", providerPort, "--spring.datasource.url=" + database + "provider")) {
                provider.start().awaitReady();
                post(provider, "/admin/faults", "{\"latencyMillis\": 1000, \"percent\": {}}");
                for (int round = 1; round <= ROUNDS; round++) {
                    for (boolean virtual : round % 2 == 1 ? new boolean[] {false, true} : new boolean[] {true, false}) {
                        measure(round, virtual, database, providerPort);
                    }
                }
            }
        }
    }

    private void measure(int round, boolean virtual, String database, int providerPort) throws Exception {
        String name = (virtual ? "virtual" : "platform") + "-" + round;
        Path recording = RESULTS.resolve(name + ".jfr").toAbsolutePath();
        Files.deleteIfExists(recording);
        try (ServiceProcess payment = new ServiceProcess("payment-service", ServiceProcess.freePort(),
                "--spring.datasource.url=" + database + "payments", "--spring.rabbitmq.port=" + ServiceProcess.freePort(),
                "--payment.provider.base-url=http://localhost:" + providerPort, "--spring.threads.virtual.enabled=" + virtual)
                .withJvmOptions("-XX:StartFlightRecording:filename=" + recording + ",settings=default")) {
            payment.start().awaitReady();
            String apiKey = new JsonMapper().readTree(post(payment, "/admin/merchants",
                    "{\"name\":\"Load\",\"commissionBps\":250,\"commissionFixed\":25}", "X-Admin-Token", "dev-admin-token")).get("apiKey").asString();
            gatling(payment, apiKey, name + "-warmup", 100, Math.min(SECONDS, 15));
            for (int rate : List.of(150, 400)) {
                System.out.printf("threads: %-10s %3d/s  %s%n", name, rate, gatling(payment, apiKey, name + "-" + rate, rate, SECONDS));
            }
            payment.stop();
        }
        System.out.printf("threads: %-10s JFR    %s%n", name, readRecording(recording));
    }

    /** In a JVM of its own, so that the load generator does not share a heap with anything. */
    private static String gatling(ServiceProcess payment, String apiKey, String name, int rate, int seconds) throws Exception {
        Path output = RESULTS.resolve(name + ".log");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        int exit = new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "--add-opens=java.base/java.lang=ALL-UNNAMED", "-Xmx512m",
                "-Drate=" + rate, "-Dseconds=" + seconds, "-DapiKey=" + apiKey, "-DbaseUrl=" + payment.uri(""), "-cp", classPath,
                "io.gatling.app.Gatling", "--simulation", AuthorizeSimulation.class.getName(), "--results-folder", RESULTS.resolve("gatling").toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start().waitFor();
        assertThat(exit).as("gatling, see %s", output).isZero();
        List<String> lines = Files.readAllLines(output);
        int summary = lines.lastIndexOf(lines.stream().filter(l -> l.contains("Global Information")).reduce((a, b) -> b).orElseThrow());
        return String.join(" ", lines.subList(summary + 1, Math.min(summary + 11, lines.size()))).replaceAll("[>\\s]+", " ");
    }

    private static String readRecording(Path recording) throws IOException {
        long peakThreads = 0;
        long pinned = 0;
        try (RecordingFile file = new RecordingFile(recording)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.JavaThreadStatistics" -> peakThreads = Math.max(peakThreads, event.getLong("activeCount"));
                    case "jdk.VirtualThreadPinned" -> pinned++;
                    default -> { }
                }
            }
        }
        return "most platform threads " + peakThreads + ", virtual threads pinned " + pinned + " times";
    }

    private String post(ServiceProcess service, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(service.uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isBetween(200, 299);
        return response.body();
    }
}
