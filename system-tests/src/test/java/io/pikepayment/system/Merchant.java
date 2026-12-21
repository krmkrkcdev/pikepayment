package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;

/** What a careful customer of the API does: after any doubt, repeat the request with the same key. */
final class Merchant {

    private static final int CLIENTS = 20;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final ServiceProcess payment;
    private final String apiKey;

    Merchant(ServiceProcess payment) throws Exception {
        this.payment = payment;
        this.apiKey = new JsonMapper().readTree(post(payment, "/admin/merchants",
                "{\"name\":\"Crash\",\"commissionBps\":250,\"commissionFixed\":25}", "X-Admin-Token", "dev-admin-token")).get("apiKey").asString();
    }

    void sendUntilAnswered(String path, String key, String body) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(payment.uri(path)).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + apiKey).header("Idempotency-Key", key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        while (true) {
            try {
                int status = HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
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

    @FunctionalInterface
    interface Request {
        void send(int number) throws Exception;
    }

    @FunctionalInterface
    interface Disaster {
        void strike() throws Exception;
    }

    /** Sends the requests from 20 clients and spreads the disasters evenly over them. */
    static void underFire(int requests, Request request, List<Disaster> disasters) throws Exception {
        AtomicInteger next = new AtomicInteger();
        AtomicInteger answered = new AtomicInteger();
        List<Future<?>> clients = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(CLIENTS)) {
            for (int c = 0; c < CLIENTS; c++) {
                clients.add(threads.submit(() -> {
                    for (int i = next.getAndIncrement(); i < requests; i = next.getAndIncrement()) {
                        request.send(i);
                        answered.incrementAndGet();
                    }
                    return null;
                }));
            }
            for (int d = 0; d < disasters.size(); d++) {
                while (answered.get() < requests * (d + 1) / (disasters.size() + 1)) {
                    Thread.sleep(5);
                }
                disasters.get(d).strike();
            }
            for (Future<?> client : clients) {
                client.get();
            }
        }
    }

    static String post(ServiceProcess service, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(service.uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return send(request.build());
    }

    static String get(ServiceProcess service, String path) throws Exception {
        return send(HttpRequest.newBuilder(service.uri(path)).build());
    }

    private static String send(HttpRequest request) throws Exception {
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", request.uri(), response.body()).isBetween(200, 299);
        return response.body();
    }
}
