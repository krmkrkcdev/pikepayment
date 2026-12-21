package io.pikepayment.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.pikepayment.simulator.ProviderBooks.Request;
import io.pikepayment.simulator.ProviderBooks.Result;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"simulator.hang=10ms", "simulator.late-delay=100ms", "simulator.callback-url=http://localhost:1/none"})
class ProviderSimulatorIT {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("postgres")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/provider");
    }

    @Autowired
    ProviderController provider;
    @Autowired
    ProviderBooks books;

    @Test
    void aLostResponseStillMovesMoney() throws Exception {
        Request request = request("tok_authorize_lost_response", Duration.ofSeconds(5));
        assertThat(provider.operate("authorize", request).getStatusCode().value()).isEqualTo(504);
        assertThat(books.find(request.operationRef())).get().extracting(Result::approved).isEqualTo(true);
    }

    @Test
    void theBooksOfOnePaymentShowEveryMovementInOrder() throws Exception {
        Request authorize = request("tok_capture_decline", Duration.ofSeconds(5));
        provider.operate("authorize", authorize);
        provider.operate("capture", new Request(UUID.randomUUID(), authorize.paymentRef(), authorize.paymentRef(), 10_000, "TRY", null,
                Instant.now().plusSeconds(5)));
        assertThat(provider.transactions(authorize.paymentRef()))
                .extracting(ProviderBooks.Movement::type, ProviderBooks.Movement::approved, ProviderBooks.Movement::declineCode)
                .containsExactly(tuple("AUTHORIZE", true, null), tuple("CAPTURE", false, "do_not_honor"));
        assertThat(provider.transactions(UUID.randomUUID())).isEmpty();
    }

    @Test
    void aLostRequestLeavesNoTrace() throws Exception {
        Request request = request("tok_authorize_lost_request", Duration.ofSeconds(5));
        assertThat(provider.operate("authorize", request).getStatusCode().value()).isEqualTo(504);
        assertThat(books.find(request.operationRef())).isEmpty();
    }

    @Test
    void lateProcessingIsInvisibleAtFirstAndAppearsLater() throws Exception {
        Request request = request("tok_authorize_late_processing", Duration.ofSeconds(5));
        provider.operate("authorize", request);
        assertThat(books.find(request.operationRef())).isEmpty();
        Optional<Result> result = Optional.empty();
        for (int i = 0; i < 100 && result.isEmpty(); i++) {
            Thread.sleep(50);
            result = books.find(request.operationRef());
        }
        assertThat(result).isPresent();
    }

    @Test
    void anExpiredRequestIsNeverProcessed() throws Exception {
        Request request = request("tok_ok", Duration.ofSeconds(-1));
        assertThat(provider.operate("authorize", request).getStatusCode().value()).isEqualTo(410);
        assertThat(books.find(request.operationRef())).isEmpty();
    }

    /** The property the whole project depends on: if we send twice, the customer really pays twice. */
    @Test
    void theProviderDoesNotProtectItsCallerFromSendingTwice() throws Exception {
        long before = books.audit().duplicates();
        Request request = request("tok_ok", Duration.ofSeconds(5));
        provider.operate("authorize", request);
        provider.operate("authorize", request);
        assertThat(books.audit().duplicates()).isEqualTo(before + 1);
    }

    private static Request request(String token, Duration validity) {
        UUID payment = UUID.randomUUID();
        return new Request(UUID.randomUUID(), payment, payment, 10_000, "TRY", token, Instant.now().plus(validity));
    }
}
