package io.pikepayment.ledger.grpc;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.pikepayment.contracts.ledger.v1.GetBalanceRequest;
import io.pikepayment.contracts.ledger.v1.GetBalanceResponse;
import io.pikepayment.contracts.ledger.v1.LedgerServiceGrpc;
import io.pikepayment.contracts.ledger.v1.RecordPayoutRequest;
import io.pikepayment.contracts.ledger.v1.RecordPayoutResponse;
import io.pikepayment.contracts.ledger.v1.ReserveRefundRequest;
import io.pikepayment.contracts.ledger.v1.ReserveRefundResponse;
import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.AccountType;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.domain.InsufficientBalanceException;
import io.pikepayment.ledger.domain.ReferenceConflictException;
import io.pikepayment.ledger.store.Ledger;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.service.GrpcService;

@GrpcService
public class LedgerGrpc extends LedgerServiceGrpc.LedgerServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(LedgerGrpc.class);

    private final Ledger ledger;

    public LedgerGrpc(Ledger ledger) {
        this.ledger = ledger;
    }

    @Override
    public void reserveRefund(ReserveRefundRequest r, StreamObserver<ReserveRefundResponse> response) {
        answer(response, () -> {
            ledger.post(Entries.reserveRefund(UUID.fromString(r.getRefundId()), UUID.fromString(r.getPaymentId()),
                    UUID.fromString(r.getMerchantId()), Currency.valueOf(r.getCurrency()), r.getAmount()));
            return ReserveRefundResponse.getDefaultInstance();
        });
    }

    @Override
    public void recordPayout(RecordPayoutRequest r, StreamObserver<RecordPayoutResponse> response) {
        answer(response, () -> {
            if (r.getPayoutId().isBlank()) {
                throw new IllegalArgumentException("payout_id is required");
            }
            ledger.post(Entries.payout(r.getPayoutId(), UUID.fromString(r.getMerchantId()),
                    Currency.valueOf(r.getCurrency()), r.getAmount()));
            return RecordPayoutResponse.getDefaultInstance();
        });
    }

    @Override
    public void getBalance(GetBalanceRequest r, StreamObserver<GetBalanceResponse> response) {
        answer(response, () -> {
            UUID merchant = UUID.fromString(r.getMerchantId());
            Currency currency = Currency.valueOf(r.getCurrency());
            return GetBalanceResponse.newBuilder()
                    .setAvailable(ledger.balance(Account.merchant(AccountType.MERCHANT_PAYABLE, merchant, currency)))
                    .setReservedForRefunds(ledger.balance(Account.merchant(AccountType.REFUND_RESERVE, merchant, currency)))
                    .build();
        });
    }

    /** One place that turns results into status codes, so that callers can rely on their meaning. */
    private static <T> void answer(StreamObserver<T> observer, Supplier<T> work) {
        T result;
        try {
            result = work.get();
        } catch (InsufficientBalanceException e) {
            observer.onError(Status.FAILED_PRECONDITION.withDescription(e.getMessage()).asRuntimeException());
            return;
        } catch (ReferenceConflictException e) {
            observer.onError(Status.ALREADY_EXISTS.withDescription(e.getMessage()).asRuntimeException());
            return;
        } catch (IllegalArgumentException e) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        } catch (RuntimeException e) {
            log.error("ledger call failed", e);
            observer.onError(Status.INTERNAL.asRuntimeException());
            return;
        }
        observer.onNext(result);
        observer.onCompleted();
    }
}
