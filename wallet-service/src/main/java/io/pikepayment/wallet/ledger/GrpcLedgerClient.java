package io.pikepayment.wallet.ledger;

import io.grpc.Channel;
import io.grpc.StatusRuntimeException;
import io.pikepayment.contracts.ledger.v1.CreditTopUpRequest;
import io.pikepayment.contracts.ledger.v1.GetWalletRequest;
import io.pikepayment.contracts.ledger.v1.LedgerServiceGrpc;
import io.pikepayment.contracts.ledger.v1.ListWalletEntriesRequest;
import io.pikepayment.contracts.ledger.v1.TransferRequest;
import io.pikepayment.contracts.ledger.v1.WithdrawRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GrpcLedgerClient implements LedgerClient {

    private static final Logger log = LoggerFactory.getLogger(GrpcLedgerClient.class);

    private final LedgerServiceGrpc.LedgerServiceBlockingStub stub;
    private final Duration deadline;

    public GrpcLedgerClient(Channel channel, Duration deadline) {
        this.stub = LedgerServiceGrpc.newBlockingStub(channel);
        this.deadline = deadline;
    }

    @Override
    public Result transfer(UUID transferId, UUID from, UUID to, String currency, long amount) {
        return call(() -> withDeadline().transfer(TransferRequest.newBuilder().setTransferId(transferId.toString())
                .setFromUserId(from.toString()).setToUserId(to.toString()).setCurrency(currency).setAmount(amount).build()));
    }

    @Override
    public Result creditTopUp(UUID paymentId, UUID walletMerchant, UUID user, String currency, long amount) {
        return call(() -> withDeadline().creditTopUp(CreditTopUpRequest.newBuilder().setPaymentId(paymentId.toString())
                .setWalletMerchantId(walletMerchant.toString()).setUserId(user.toString()).setCurrency(currency).setAmount(amount).build()));
    }

    @Override
    public Result withdraw(UUID withdrawalId, UUID user, String currency, long amount) {
        return call(() -> withDeadline().withdraw(WithdrawRequest.newBuilder().setWithdrawalId(withdrawalId.toString())
                .setUserId(user.toString()).setCurrency(currency).setAmount(amount).build()));
    }

    @Override
    public Optional<Long> balance(UUID user, String currency) {
        try {
            return Optional.of(withDeadline().getWallet(GetWalletRequest.newBuilder().setUserId(user.toString()).setCurrency(currency).build())
                    .getBalance());
        } catch (StatusRuntimeException e) {
            log.warn("ledger did not answer: {}", e.getStatus());
            return Optional.empty();
        }
    }

    @Override
    public Optional<List<Movement>> history(UUID user, String currency, int limit) {
        try {
            return Optional.of(withDeadline().listWalletEntries(ListWalletEntriesRequest.newBuilder().setUserId(user.toString())
                            .setCurrency(currency).setLimit(limit).build()).getEntriesList().stream()
                    .map(e -> new Movement(e.getReference(), e.getKind(), Instant.ofEpochMilli(e.getCreatedAt()), e.getAmount(), e.getBalanceAfter()))
                    .toList());
        } catch (StatusRuntimeException e) {
            log.warn("ledger did not answer: {}", e.getStatus());
            return Optional.empty();
        }
    }

    /** A deadline is a point in time, so a new one is needed for every call. gRPC has none by default. */
    protected LedgerServiceGrpc.LedgerServiceBlockingStub withDeadline() {
        return stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS);
    }

    protected static Result call(Runnable call) {
        try {
            call.run();
            return Result.DONE;
        } catch (StatusRuntimeException e) {
            return switch (e.getStatus().getCode()) {
                case FAILED_PRECONDITION -> Result.REFUSED;
                // A reused id with other content, or a request that makes no sense: a bug on our side.
                // Hiding it behind a retry would only delay finding it.
                case ALREADY_EXISTS, INVALID_ARGUMENT -> throw new IllegalStateException("ledger rejected the request", e);
                default -> {
                    log.warn("no answer from the ledger: {}", e.getStatus());
                    yield Result.NO_ANSWER;
                }
            };
        }
    }
}
