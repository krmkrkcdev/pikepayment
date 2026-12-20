package io.pikepayment.payment;

import io.pikepayment.payment.store.Operation;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.store.RefundStore;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Finds work that was left unfinished by a timeout or a crash. Safe to run on every instance at the same time. */
@Component
public class Recovery {

    private static final Logger log = LoggerFactory.getLogger(Recovery.class);
    private static final int BATCH = 50;
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Duration ORPHAN_AGE = Duration.ofSeconds(5);

    private final PaymentStore store;
    private final Operations operations;
    private final RefundStore refundStore;
    private final Refunds refunds;
    private final Clock clock;

    public Recovery(PaymentStore store, Operations operations, RefundStore refundStore, Refunds refunds, Clock clock) {
        this.refundStore = refundStore;
        this.refunds = refunds;
        this.store = store;
        this.operations = operations;
        this.clock = clock;
    }

    /** Asks the provider about overdue operations. */
    public int resolveOverdue() {
        List<Operation> overdue = store.claimOverdue(BATCH, clock.instant().plus(LEASE));
        forEachInParallel(overdue, operations::resolve);
        return overdue.size();
    }

    /**
     * Sends authorizations whose process died between planning and sending. Every other operation is
     * driven by a message, which the broker keeps until it is processed.
     */
    public int executeOrphans() {
        List<UUID> orphans = store.orphanedAuthorizations(BATCH, clock.instant().minus(ORPHAN_AGE));
        forEachInParallel(orphans, operations::execute);
        return orphans.size();
    }

    /** Asks the ledger again about reservations without an answer. Safe, because the ledger books a refund id once. */
    public int reserveAgain() {
        List<UUID> waiting = refundStore.claimReserving(BATCH, clock.instant().plus(LEASE));
        forEachInParallel(waiting, refunds::reserve);
        return waiting.size();
    }

    private static <T> void forEachInParallel(List<T> items, Consumer<T> work) {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            items.forEach(item -> threads.submit(() -> {
                try {
                    work.accept(item);
                } catch (RuntimeException e) {
                    log.error("recovery of {} failed, it will be tried again", item, e);
                }
            }));
        }
    }
}
