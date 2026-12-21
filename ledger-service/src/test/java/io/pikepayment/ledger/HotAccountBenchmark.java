package io.pikepayment.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.store.Ledger;
import io.pikepayment.ledger.store.LedgerAudit;
import java.util.ArrayList;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Every capture touches the same two platform accounts. How much does it help to spread their balance over several rows?
 *
 * <p>Skipped unless asked for: a busy machine makes the numbers worthless. Run it alone, with nothing else using the machine:
 * {@code ./mvnw -pl contracts,ledger-service verify -Dit.test=HotAccountBenchmark -Dsurefire.skip=true -Dbenchmark=true}
 */
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=32")
@EnabledIfSystemProperty(named = "benchmark", matches = "true")
class HotAccountBenchmark extends PostgresTest {

    private static final int WRITERS = 32;
    private static final int SECONDS = Integer.getInteger("benchmark.seconds", 10);
    private static final int ROUNDS = 3;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    LedgerAudit audit;

    @Test
    void captures() throws Exception {
        List<Integer> variants = List.of(1, 4, 16, 64);
        for (int slots : variants) {
            run(slots, 5); // warm-up: JIT, pool and caches
        }
        // Alternating rounds, so that a slow growth of the tables or a warm machine does not favour one variant.
        for (int round = 1; round <= ROUNDS; round++) {
            for (int slots : variants) {
                System.out.printf("hot-account: round %d slots %2d %s%n", round, slots, run(slots, SECONDS));
            }
        }
        assertThat(audit.run().clean()).isTrue();
    }

    private String run(int slots, int seconds) throws Exception {
        Ledger ledger = new Ledger(jdbc, new LedgerProperties(slots));
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        List<Future<List<Long>>> writers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(WRITERS)) {
            for (int w = 0; w < WRITERS; w++) {
                writers.add(threads.submit(() -> {
                    List<Long> latencies = new ArrayList<>();
                    while (System.nanoTime() < end) {
                        // A new merchant each time: only the platform accounts are shared.
                        var entry = Entries.capture(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Currency.TRY, 10_000, 275);
                        long start = System.nanoTime();
                        transaction.executeWithoutResult(tx -> ledger.post(entry));
                        latencies.add(System.nanoTime() - start);
                    }
                    return latencies;
                }));
            }
        }
        List<Long> all = new ArrayList<>();
        for (Future<List<Long>> writer : writers) {
            all.addAll(writer.get());
        }
        long[] sorted = all.stream().mapToLong(Long::longValue).sorted().toArray();
        return "%6d captures/s  p50 %6.1f ms  p99 %6.1f ms".formatted(sorted.length / seconds,
                sorted[sorted.length / 2] / 1e6, sorted[(int) (sorted.length * 0.99)] / 1e6);
    }
}
