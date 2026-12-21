package io.pikepayment.payment.ledger;

import io.grpc.Channel;
import io.grpc.StatusRuntimeException;
import io.pikepayment.contracts.ledger.v1.GetBalanceRequest;
import io.pikepayment.contracts.ledger.v1.GetBalanceResponse;
import io.pikepayment.contracts.ledger.v1.LedgerServiceGrpc;
import io.pikepayment.contracts.ledger.v1.ListEntriesRequest;
import io.pikepayment.contracts.ledger.v1.RecordPayoutRequest;
import io.pikepayment.contracts.ledger.v1.ReserveRefundRequest;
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
    public Result reserveRefund(UUID refundId, UUID paymentId, UUID merchantId, String currency, long amount) {
        return call(() -> withDeadline().reserveRefund(ReserveRefundRequest.newBuilder().setRefundId(refundId.toString())
                .setPaymentId(paymentId.toString()).setMerchantId(merchantId.toString()).setCurrency(currency).setAmount(amount).build()));
    }

    @Override
    public Result recordPayout(String payoutId, UUID merchantId, String currency, long amount) {
        return call(() -> withDeadline().recordPayout(RecordPayoutRequest.newBuilder().setPayoutId(payoutId)
                .setMerchantId(merchantId.toString()).setCurrency(currency).setAmount(amount).build()));
    }

    @Override
    public Optional<Balance> balance(UUID merchantId, String currency) {
        try {
            GetBalanceResponse b = withDeadline().getBalance(
                    GetBalanceRequest.newBuilder().setMerchantId(merchantId.toString()).setCurrency(currency).build());
            return Optional.of(new Balance(b.getAvailable(), b.getReservedForRefunds()));
        } catch (StatusRuntimeException e) {
            log.warn("ledger did not answer: {}", e.getStatus());
            return Optional.empty();
        }
    }

    @Override
    public Optional<List<Entry>> entries(UUID paymentId) {
        try {
            return Optional.of(withDeadline().listEntries(ListEntriesRequest.newBuilder().setPaymentId(paymentId.toString()).build())
                    .getEntriesList().stream().map(e -> new Entry(e.getReference(), e.getKind(), Instant.ofEpochMilli(e.getCreatedAt()),
                            e.getLinesList().stream().map(l -> new Line(l.getAccount(), l.getDirection(), l.getAmount(), l.getCurrency())).toList()))
                    .toList());
        } catch (StatusRuntimeException e) {
            log.warn("ledger did not answer: {}", e.getStatus());
            return Optional.empty();
        }
    }

    /** A deadline is a point in time, so a new one is needed for every call. gRPC has none by default. */
    private LedgerServiceGrpc.LedgerServiceBlockingStub withDeadline() {
        return stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static Result call(Runnable call) {
        try {
            call.run();
            return Result.DONE;
        } catch (StatusRuntimeException e) {
            return switch (e.getStatus().getCode()) {
                case FAILED_PRECONDITION -> Result.INSUFFICIENT_BALANCE;
                case ALREADY_EXISTS -> Result.CONFLICT;
                // A bug on our side. Hiding it behind a retry would only delay finding it.
                case INVALID_ARGUMENT -> throw new IllegalStateException("ledger rejected the request", e);
                default -> {
                    log.warn("no answer from the ledger: {}", e.getStatus());
                    yield Result.NO_ANSWER;
                }
            };
        }
    }
}
