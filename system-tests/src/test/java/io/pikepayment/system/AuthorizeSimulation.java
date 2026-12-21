package io.pikepayment.system;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.Simulation;
import java.util.UUID;

/** Open load: new requests arrive at a fixed rate whether or not the service keeps up, as customers do. */
public class AuthorizeSimulation extends Simulation {

    public AuthorizeSimulation() {
        setUp(scenario("authorize").exec(http("authorize").post("/v1/payments")
                        .header("Authorization", "Bearer " + System.getProperty("apiKey"))
                        .header("Idempotency-Key", session -> UUID.randomUUID().toString())
                        .header("Content-Type", "application/json")
                        .body(StringBody("{\"amount\":10000,\"currency\":\"TRY\",\"cardToken\":\"tok_ok\",\"autoCapture\":false}"))
                        .check(status().is(201)))
                .injectOpen(constantUsersPerSec(Integer.getInteger("rate")).during(Integer.getInteger("seconds"))))
                .protocols(http.baseUrl(System.getProperty("baseUrl")).shareConnections())
                .assertions(global().failedRequests().count().is(0L));
    }
}
