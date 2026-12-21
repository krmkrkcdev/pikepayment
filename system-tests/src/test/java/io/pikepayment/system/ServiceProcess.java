package io.pikepayment.system;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** One service in its own JVM, so it can really be killed. */
final class ServiceProcess implements AutoCloseable {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final String name;
    private final int port;
    private final List<String> command;
    private Process process;

    ServiceProcess(String name, int port, String... arguments) throws IOException {
        this.name = name;
        this.port = port;
        File[] jars = new File("../" + name + "/target").listFiles((d, f) -> f.startsWith(name) && f.endsWith(".jar"));
        if (jars == null || jars.length != 1) {
            throw new IllegalStateException("expected one jar of " + name + ", found " + Arrays.toString(jars));
        }
        command = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java", "-Xmx256m", "-jar",
                jars[0].getPath(), "--server.port=" + port));
        command.addAll(List.of(arguments));
    }

    ServiceProcess withJvmOptions(String... options) {
        command.addAll(1, List.of(options));
        return this;
    }

    /** Runs the "migrate" step of a service to its end. */
    static void migrate(String name, Map<String, String> environment) throws IOException, InterruptedException {
        ServiceProcess step = new ServiceProcess(name, 0);
        List<String> command = new ArrayList<>(step.command.subList(0, step.command.size() - 1));
        command.add("migrate");
        Path log = Files.createDirectories(Path.of("target/logs")).resolve(name + "-migrate.log");
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(environment);
        int exit = builder.start().waitFor();
        if (exit != 0) {
            throw new IllegalStateException("migration of " + name + " ended with " + exit + ", see " + log);
        }
    }

    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    ServiceProcess start() throws IOException {
        Path logs = Files.createDirectories(Path.of("target/logs"));
        process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logs.resolve(name + ".log").toFile())).start();
        return this;
    }

    ServiceProcess awaitReady() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        HttpRequest request = HttpRequest.newBuilder(uri("/actuator/health/readiness")).timeout(Duration.ofSeconds(2)).build();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException(name + " ended with " + process.exitValue() + ", see target/logs");
            }
            try {
                if (HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    return this;
                }
            } catch (IOException notYet) {
                // still starting
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException(name + " did not become ready, see target/logs");
    }

    /** SIGKILL: no shutdown hook, no finally block, no flush. */
    void kill() throws InterruptedException {
        process.destroyForcibly().waitFor();
    }

    /** SIGTERM: the JVM gets the chance to finish, for example to write a flight recording. */
    void stop() throws InterruptedException {
        process.destroy();
        process.waitFor();
    }

    @Override
    public void close() throws InterruptedException {
        if (process != null) {
            kill();
        }
    }
}
