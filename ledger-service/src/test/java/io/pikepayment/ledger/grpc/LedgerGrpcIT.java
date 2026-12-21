package io.pikepayment.ledger.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.InsecureServerCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.pikepayment.contracts.ledger.v1.CreditTopUpRequest;
import io.pikepayment.contracts.ledger.v1.Entry;
import io.pikepayment.contracts.ledger.v1.GetWalletRequest;
import io.pikepayment.contracts.ledger.v1.ListWalletEntriesRequest;
import io.pikepayment.contracts.ledger.v1.TransferRequest;
import io.pikepayment.contracts.ledger.v1.WalletEntry;
import io.pikepayment.contracts.ledger.v1.WithdrawRequest;
import io.pikepayment.contracts.ledger.v1.GetBalanceRequest;
import io.pikepayment.contracts.ledger.v1.LedgerServiceGrpc;
import io.pikepayment.contracts.ledger.v1.Line;
import io.pikepayment.contracts.ledger.v1.ListEntriesRequest;
import io.pikepayment.contracts.ledger.v1.RecordPayoutRequest;
import io.pikepayment.contracts.ledger.v1.ReserveRefundRequest;
import io.pikepayment.ledger.PostgresTest;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.domain.EntryKind;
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
    void aWalletIsFilledByATopUpAndEmptiedByATransferAndAWithdrawal() {
        UUID walletMerchant = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        String alice = UUID.randomUUID().toString();
        String bob = UUID.randomUUID().toString();
        ledger.post(Entries.capture(UUID.randomUUID(), payment, walletMerchant, Currency.TRY, 10_000, 0));
        var topUp = CreditTopUpRequest.newBuilder().setPaymentId(payment.toString()).setWalletMerchantId(walletMerchant.toString())
                .setUserId(alice).setCurrency("TRY").setAmount(10_000).build();
        client.creditTopUp(topUp);
        client.creditTopUp(topUp);
        String transferId = UUID.randomUUID().toString();
        var transfer = TransferRequest.newBuilder().setTransferId(transferId).setFromUserId(alice).setToUserId(bob)
                .setCurrency("TRY").setAmount(2_500).build();
        client.transfer(transfer);
        client.transfer(transfer);
        client.withdraw(WithdrawRequest.newBuilder().setWithdrawalId(UUID.randomUUID().toString()).setUserId(alice)
                .setCurrency("TRY").setAmount(1_000).build());

        assertThat(wallet(alice)).isEqualTo(6_500);
        assertThat(wallet(bob)).isEqualTo(2_500);
        var history = client.listWalletEntries(ListWalletEntriesRequest.newBuilder().setUserId(alice).setCurrency("TRY").setLimit(10).build())
                .getEntriesList();
        assertThat(history).extracting(WalletEntry::getKind, WalletEntry::getAmount, WalletEntry::getBalanceAfter).containsExactly(
                tuple("WITHDRAWAL", -1_000L, 6_500L), tuple("TRANSFER", -2_500L, 7_500L), tuple("TOP_UP", 10_000L, 10_000L));
        assertThat(client.listWalletEntries(ListWalletEntriesRequest.newBuilder().setUserId(alice).setCurrency("TRY").setLimit(1).build())
                .getEntriesList()).extracting(WalletEntry::getKind).containsExactly("WITHDRAWAL");
    }

    @Test
    void aWalletRefusesToGoBelowZeroAndAReusedIdWithOtherContent() {
        String alice = UUID.randomUUID().toString();
        String bob = UUID.randomUUID().toString();
        String transferId = UUID.randomUUID().toString();
        assertThatThrownBy(() -> client.transfer(TransferRequest.newBuilder().setTransferId(transferId).setFromUserId(alice)
                .setToUserId(bob).setCurrency("TRY").setAmount(1).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION));

        UUID walletMerchant = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        ledger.post(Entries.capture(UUID.randomUUID(), payment, walletMerchant, Currency.TRY, 500, 0));
        ledger.post(Entries.topUp(payment, walletMerchant, UUID.fromString(alice), Currency.TRY, 500));
        client.transfer(TransferRequest.newBuilder().setTransferId(transferId).setFromUserId(alice).setToUserId(bob)
                .setCurrency("TRY").setAmount(100).build());
        assertThatThrownBy(() -> client.transfer(TransferRequest.newBuilder().setTransferId(transferId).setFromUserId(alice)
                .setToUserId(bob).setCurrency("TRY").setAmount(200).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.ALREADY_EXISTS));
        assertThatThrownBy(() -> client.transfer(TransferRequest.newBuilder().setTransferId(UUID.randomUUID().toString()).setFromUserId(alice)
                .setToUserId(alice).setCurrency("TRY").setAmount(1).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        assertThat(wallet(alice)).isEqualTo(400);
    }

    @Test
    void aTopUpNeedsACapturedPaymentBehindIt() {
        UUID walletMerchant = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        String alice = UUID.randomUUID().toString();
        var topUp = CreditTopUpRequest.newBuilder().setPaymentId(payment.toString()).setWalletMerchantId(walletMerchant.toString())
                .setUserId(alice).setCurrency("TRY").setAmount(1_000).build();
        assertThatThrownBy(() -> client.creditTopUp(topUp))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION));

        // Money the wallet merchant got from another payment does not count either.
        ledger.post(Entries.capture(UUID.randomUUID(), UUID.randomUUID(), walletMerchant, Currency.TRY, 5_000, 0));
        assertThatThrownBy(() -> client.creditTopUp(topUp)).isInstanceOf(StatusRuntimeException.class);

        ledger.post(Entries.capture(UUID.randomUUID(), payment, walletMerchant, Currency.TRY, 1_000, 0));
        assertThatThrownBy(() -> client.creditTopUp(topUp.toBuilder().setAmount(1_001).build())).isInstanceOf(StatusRuntimeException.class);
        client.creditTopUp(topUp);
        assertThat(wallet(alice)).isEqualTo(1_000);
    }

    private long wallet(String user) {
        return client.getWallet(GetWalletRequest.newBuilder().setUserId(user).setCurrency("TRY").build()).getBalance();
    }

    @Test
    void theEntriesOfAPaymentComeInTheOrderTheyWereBooked() {
        UUID payment = UUID.randomUUID();
        UUID refund = UUID.randomUUID();
        ledger.post(Entries.capture(UUID.randomUUID(), payment, merchant, Currency.TRY, 10_000, 275));
        var reservation = Entries.reserveRefund(refund, payment, merchant, Currency.TRY, 3_890);
        ledger.post(reservation);
        ledger.post(reservation.reversal("refund-release:" + refund, EntryKind.REFUND_RELEASE));

        var entries = client.listEntries(ListEntriesRequest.newBuilder().setPaymentId(payment.toString()).build()).getEntriesList();

        assertThat(entries).extracting(Entry::getKind).containsExactly("CAPTURE", "REFUND_RESERVATION", "REFUND_RELEASE");
        assertThat(entries.getFirst().getLinesList()).extracting(Line::getAccount, Line::getDirection, Line::getAmount).containsExactly(
                tuple("PROVIDER_RECEIVABLE", "D", 10_000L), tuple("MERCHANT_PAYABLE", "C", 9_725L), tuple("COMMISSION_REVENUE", "C", 275L));
        assertThat(entries).allSatisfy(e -> assertThat(e.getLinesList().stream()
                .mapToLong(l -> l.getDirection().equals("D") ? l.getAmount() : -l.getAmount()).sum()).isZero());
        assertThat(client.listEntries(ListEntriesRequest.newBuilder().setPaymentId(UUID.randomUUID().toString()).build()).getEntriesList()).isEmpty();
        assertThatThrownBy(() -> client.listEntries(ListEntriesRequest.newBuilder().setPaymentId("nope").build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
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
