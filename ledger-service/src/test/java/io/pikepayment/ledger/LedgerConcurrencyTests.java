package io.pikepayment.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.AccountType;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.domain.EntryKind;
import io.pikepayment.ledger.domain.InsufficientBalanceException;
import io.pikepayment.ledger.domain.JournalEntry;
import io.pikepayment.ledger.store.Ledger;
import io.pikepayment.ledger.store.LedgerAudit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;

/** Runs twice, with one balance row per account and with many: see the two subclasses. */
abstract class LedgerConcurrencyTests extends PostgresTest {

    private static final int THREADS = 16;

    @Autowired
    Ledger ledger;
    @Autowired
    LedgerAudit audit;

    private final UUID merchant = UUID.randomUUID();
    private final Account payable = Account.merchant(AccountType.MERCHANT_PAYABLE, merchant, Currency.TRY);
    private final Account reserve = Account.merchant(AccountType.REFUND_RESERVE, merchant, Currency.TRY);

    @Test
    void concurrentCopiesOfOneEntryAreBookedOnce() throws Exception {
        JournalEntry entry = Entries.capture(UUID.randomUUID(), UUID.randomUUID(), merchant, Currency.TRY, 1_000, 30);
        List<Boolean> results = inParallel(THREADS, i -> ledger.post(entry));
        assertThat(results).containsOnlyOnce(true);
        assertThat(ledger.balance(payable)).isEqualTo(970);
    }

    @Test
    void concurrentWithdrawalsNeverOverdrawTheMerchant() throws Exception {
        for (int i = 0; i < 10; i++) {
            ledger.post(Entries.capture(UUID.randomUUID(), UUID.randomUUID(), merchant, Currency.TRY, 100, 0));
        }
        // 1000 available, 16 x 150 requested: exactly six can succeed.
        List<Boolean> results = inParallel(THREADS, i -> {
            try {
                return ledger.post(Entries.payout(merchant + "-" + i, merchant, Currency.TRY, 150));
            } catch (InsufficientBalanceException e) {
                return false;
            }
        });
        assertThat(results).filteredOn(r -> r).hasSize(6);
        assertThat(ledger.balance(payable)).isEqualTo(100);
        assertThat(audit.run().clean()).isTrue();
    }

    @Test
    void concurrentTransfersNeverOverdrawAWallet() throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        fundWallet(alice, 1_000);
        // 1000 in Alice's wallet, 16 x 150 requested: exactly six can succeed.
        List<Boolean> results = inParallel(THREADS, i -> {
            try {
                return ledger.post(Entries.transfer(UUID.randomUUID(), alice, bob, Currency.TRY, 150));
            } catch (InsufficientBalanceException e) {
                return false;
            }
        });
        assertThat(results).filteredOn(r -> r).hasSize(6);
        assertThat(ledger.balance(Account.wallet(alice, Currency.TRY))).isEqualTo(100);
        assertThat(ledger.balance(Account.wallet(bob, Currency.TRY))).isEqualTo(900);
        assertThat(audit.run().clean()).isTrue();
    }

    @Test
    void transfersInBothDirectionsAtOnceDoNotDeadlock() throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        fundWallet(alice, 500);
        fundWallet(bob, 500);
        List<Boolean> results = inParallel(THREADS, i -> i % 2 == 0
                ? ledger.post(Entries.transfer(UUID.randomUUID(), alice, bob, Currency.TRY, 10))
                : ledger.post(Entries.transfer(UUID.randomUUID(), bob, alice, Currency.TRY, 10)));
        assertThat(results).containsOnly(true);
        assertThat(ledger.balance(Account.wallet(alice, Currency.TRY)) + ledger.balance(Account.wallet(bob, Currency.TRY))).isEqualTo(1_000);
        assertThat(audit.run().clean()).isTrue();
    }

    /** A captured card payment of the wallet merchant, moved into the wallet. */
    private void fundWallet(UUID user, long amount) {
        UUID walletMerchant = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        ledger.post(Entries.capture(UUID.randomUUID(), payment, walletMerchant, Currency.TRY, amount, 0));
        ledger.post(Entries.topUp(payment, walletMerchant, user, Currency.TRY, amount));
    }

    /**
     * Property-based test: random business events from several threads, then the invariants.
     * The seed is in the test name; run with -Dproperty.seed=N to repeat a failure.
     */
    @ParameterizedTest(name = "seed {0}")
    @MethodSource("seeds")
    void anyMixOfEventsKeepsTheBooksBalanced(long seed) throws Exception {
        long entriesBefore = audit.run().entries();
        List<long[]> perThread = inParallel(8, i -> runRandomEvents(new Random(seed * 31 + i)));

        long expectedPayable = perThread.stream().mapToLong(r -> r[0]).sum();
        long expectedReserve = perThread.stream().mapToLong(r -> r[1]).sum();
        long booked = perThread.stream().mapToLong(r -> r[2]).sum();

        assertThat(ledger.balance(payable)).isEqualTo(expectedPayable).isNotNegative();
        assertThat(ledger.balance(reserve)).isEqualTo(expectedReserve).isNotNegative();
        LedgerAudit.Result result = audit.run();
        assertThat(result.clean()).as("%s", result).isTrue();
        assertThat(result.entries() - entriesBefore).isEqualTo(booked);
    }

    static List<Long> seeds() {
        Long fixed = Long.getLong("property.seed");
        return fixed != null ? List.of(fixed) : new Random().longs(8).boxed().toList();
    }

    /** Returns the expected change of the payable and reserve balances, and the number of booked entries. */
    private long[] runRandomEvents(Random random) {
        long[] expected = new long[3];
        List<JournalEntry> openReservations = new ArrayList<>();
        JournalEntry previous = null;
        for (int step = 0; step < 60; step++) {
            long amount = 1 + random.nextInt(10_000);
            JournalEntry entry = switch (random.nextInt(6)) {
                case 0, 1 -> Entries.capture(new UUID(random.nextLong(), random.nextLong()), UUID.randomUUID(), merchant,
                        Currency.TRY, amount, random.nextLong(amount + 1));
                case 2 -> Entries.payout(merchant + "-" + random.nextLong(), merchant, Currency.TRY, amount);
                case 3 -> Entries.reserveRefund(new UUID(random.nextLong(), random.nextLong()), UUID.randomUUID(), merchant,
                        Currency.TRY, amount);
                case 4 -> openReservations.isEmpty() ? null
                        : release(openReservations.remove(random.nextInt(openReservations.size())));
                default -> previous; // the same message delivered again
            };
            if (entry == null) {
                continue;
            }
            try {
                if (ledger.post(entry)) {
                    expected[0] += change(entry, payable);
                    expected[1] += change(entry, reserve);
                    expected[2]++;
                    if (entry.kind() == EntryKind.REFUND_RESERVATION) {
                        openReservations.add(entry);
                    }
                }
                previous = entry;
            } catch (InsufficientBalanceException rejected) {
                // A correct answer. The invariants below prove that nothing was booked.
            }
        }
        return expected;
    }

    private static JournalEntry release(JournalEntry reservation) {
        return reservation.reversal("release:" + reservation.reference(), EntryKind.REFUND_RELEASE);
    }

    private static long change(JournalEntry entry, Account account) {
        return entry.postings().stream().filter(p -> p.account().equals(account)).mapToLong(p -> p.signedAmount()).sum();
    }

    private interface Task<T> {
        T run(int index) throws Exception;
    }

    private static <T> List<T> inParallel(int threads, Task<T> task) throws Exception {
        CyclicBarrier start = new CyclicBarrier(threads);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<T>> calls = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                calls.add(() -> {
                    start.await();
                    return task.run(index);
                });
            }
            List<T> results = new ArrayList<>();
            for (Future<T> f : pool.invokeAll(calls)) {
                results.add(f.get());
            }
            return results;
        }
    }
}
