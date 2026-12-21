package io.pikepayment.payment.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.InsecureServerCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.pikepayment.contracts.ledger.v1.GetBalanceRequest;
import io.pikepayment.contracts.ledger.v1.GetBalanceResponse;
import io.pikepayment.contracts.ledger.v1.LedgerServiceGrpc;
import io.pikepayment.contracts.ledger.v1.ReserveRefundRequest;
import io.pikepayment.contracts.ledger.v1.ReserveRefundResponse;
import io.pikepayment.payment.ledger.LedgerClient.Result;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Against a real gRPC server, because deadlines and status codes are what is tested. */
class GrpcLedgerClientTest {

    /** null: never answer. */
    private volatile Status answer = Status.OK;
    private Server server;
    private ManagedChannel channel;
    private GrpcLedgerClient client;

    @BeforeEach
    void start() throws IOException {
        server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create()).addService(new LedgerServiceGrpc.LedgerServiceImplBase() {
            @Override
            public void reserveRefund(ReserveRefundRequest request, StreamObserver<ReserveRefundResponse> observer) {
                reply(observer, ReserveRefundResponse.getDefaultInstance());
            }

            @Override
            public void getBalance(GetBalanceRequest request, StreamObserver<GetBalanceResponse> observer) {
                reply(observer, GetBalanceResponse.newBuilder().setAvailable(7).setReservedForRefunds(3).build());
            }
        }).build().start();
        channel = Grpc.newChannelBuilder("localhost:" + server.getPort(), InsecureChannelCredentials.create()).build();
        client = new GrpcLedgerClient(channel, Duration.ofMillis(500));
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void statusCodesBecomeResults() {
        assertThat(reserve()).isEqualTo(Result.DONE);
        answer = Status.FAILED_PRECONDITION;
        assertThat(reserve()).isEqualTo(Result.INSUFFICIENT_BALANCE);
        answer = Status.ALREADY_EXISTS;
        assertThat(reserve()).isEqualTo(Result.CONFLICT);
        answer = Status.INTERNAL;
        assertThat(reserve()).isEqualTo(Result.NO_ANSWER);
        answer = Status.INVALID_ARGUMENT;
        assertThatThrownBy(this::reserve).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aSilentLedgerDoesNotHoldUsLongerThanTheDeadline() {
        answer = null;
        long start = System.nanoTime();
        assertThat(reserve()).isEqualTo(Result.NO_ANSWER);
        assertThat(client.balance(UUID.randomUUID(), "TRY")).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(5));
    }

    @Test
    void aLedgerThatIsDownIsNoAnswerEither() {
        assertThat(client.balance(UUID.randomUUID(), "TRY")).contains(new LedgerClient.Balance(7, 3));
        server.shutdownNow();
        assertThat(reserve()).isEqualTo(Result.NO_ANSWER);
    }

    private Result reserve() {
        return client.reserveRefund(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "TRY", 1);
    }

    private <T> void reply(StreamObserver<T> observer, T value) {
        if (answer == null) {
            return;
        }
        if (answer.isOk()) {
            observer.onNext(value);
            observer.onCompleted();
        } else {
            observer.onError(answer.asRuntimeException());
        }
    }
}
