package io.pikepayment.ledger.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.InsecureServerCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.pikepayment.contracts.ledger.v1.GetBalanceRequest;
import io.pikepayment.contracts.ledger.v1.LedgerServiceGrpc;
import io.pikepayment.contracts.ledger.v1.RecordPayoutRequest;
import io.pikepayment.contracts.ledger.v1.ReserveRefundRequest;
import io.pikepayment.ledger.PostgresTest;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.store.Ledger;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LedgerGrpcIT extends PostgresTest {

    @Autowired
    LedgerGrpc service;
    @Autowired
    Ledger ledger;

    private final UUID merchant = UUID.randomUUID();
    private final ReserveRefundRequest reserve = ReserveRefundRequest.newBuilder().setRefundId(UUID.randomUUID().toString())
            .setPaymentId(UUID.randomUUID().toString()).setMerchantId(merchant.toString()).setCurrency("TRY").setAmount(600).build();
    private Server server;
    private ManagedChannel channel;
    private LedgerServiceGrpc.LedgerServiceBlockingStub client;

    @BeforeEach
    void start() throws IOException {
        server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create()).addService(service).build().start();
        channel = Grpc.newChannelBuilder("localhost:" + server.getPort(), InsecureChannelCredentials.create()).build();
        client = LedgerServiceGrpc.newBlockingStub(channel);
        ledger.post(Entries.capture(UUID.randomUUID(), UUID.randomUUID(), merchant, Currency.TRY, 1_000, 0));
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void aReservationMovesMoneyOnceHoweverOftenItIsRepeated() {
        client.reserveRefund(reserve);
        client.reserveRefund(reserve);
        var balance = client.getBalance(GetBalanceRequest.newBuilder().setMerchantId(merchant.toString()).setCurrency("TRY").build());
        assertThat(balance.getAvailable()).isEqualTo(400);
        assertThat(balance.getReservedForRefunds()).isEqualTo(600);
    }

    @Test
    void everyFailureHasItsOwnStatusCode() {
        client.reserveRefund(reserve);
        assertStatus(Status.Code.ALREADY_EXISTS, () -> client.reserveRefund(reserve.toBuilder().setAmount(1).build()));
        assertStatus(Status.Code.FAILED_PRECONDITION,
                () -> client.reserveRefund(reserve.toBuilder().setRefundId(UUID.randomUUID().toString()).build()));
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> client.reserveRefund(reserve.toBuilder().setRefundId("x").build()));
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> client.recordPayout(RecordPayoutRequest.getDefaultInstance()));
    }

    @Test
    void aPayoutReducesTheBalance() {
        client.recordPayout(RecordPayoutRequest.newBuilder().setPayoutId("p-" + merchant).setMerchantId(merchant.toString())
                .setCurrency("TRY").setAmount(250).build());
        assertThat(client.getBalance(GetBalanceRequest.newBuilder().setMerchantId(merchant.toString()).setCurrency("TRY").build())
                .getAvailable()).isEqualTo(750);
    }

    private static void assertStatus(Status.Code code, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                e -> assertThat(e.getStatus().getCode()).isEqualTo(code));
    }
}
