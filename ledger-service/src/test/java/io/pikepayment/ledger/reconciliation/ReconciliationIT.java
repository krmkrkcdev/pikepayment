package io.pikepayment.ledger.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.ledger.PostgresTest;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.reconciliation.Differences.Difference;
import io.pikepayment.ledger.reconciliation.Differences.Kind;
import io.pikepayment.ledger.reconciliation.Reconciliation.Result;
import io.pikepayment.ledger.store.Ledger;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "reconciliation.chunk-size=2")
class ReconciliationIT extends PostgresTest {

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void directory(DynamicPropertyRegistry registry) {
        registry.add("reconciliation.directory", directory::toString);
    }

    /** Every test has a day of its own, because nothing in the ledger can be deleted. */
    private static final AtomicInteger DAYS = new AtomicInteger();

    @Autowired
    Reconciliation reconciliation;
    @Autowired
    Differences differences;
    @Autowired
    Ledger ledger;
    @Autowired
    JdbcTemplate jdbc;

    private final LocalDate day = LocalDate.of(2026, 1, 1).plusDays(10L * DAYS.incrementAndGet());
    private final Instant noon = day.atTime(12, 0).toInstant(ZoneOffset.UTC);
    private final UUID merchant = UUID.randomUUID();
    private final List<String> file = new ArrayList<>();

    @Test
    void booksThatAgreeHaveNoDifferences() throws IOException {
        for (int i = 0; i < 7; i++) {
            report("CAPTURE", book(1_000, noon), 1_000, "TRY");
        }
        UUID refund = UUID.randomUUID();
        ledger.post(Entries.reserveRefund(refund, UUID.randomUUID(), merchant, Currency.TRY, 500));
        ledger.post(Entries.refund(refund, UUID.randomUUID(), merchant, Currency.TRY, 500, 0).processedAt(noon));
        report("REFUND", refund, 500, "TRY");
        deliverFile();

        assertThat(reconciliation.run(day)).isEqualTo(Result.COMPLETED);
        assertThat(differences.of(day)).isEmpty();
        assertThat(loaded()).isEqualTo(8);
        assertThat(reconciliation.run(day)).isEqualTo(Result.ALREADY_DONE);
    }

    @Test
    void everyKindOfDifferenceIsFound() throws IOException {
        UUID unknown = UUID.randomUUID();
        report("CAPTURE", unknown, 1_000, "TRY");
        UUID unreported = book(1_000, noon);
        UUID wrongAmount = book(1_000, noon);
        report("CAPTURE", wrongAmount, 999, "TRY");
        UUID wrongCurrency = book(1_000, noon);
        report("CAPTURE", wrongCurrency, 1_000, "USD");
        UUID twice = book(1_000, noon);
        report("CAPTURE", twice, 1_000, "TRY");
        report("CAPTURE", twice, 1_000, "TRY");
        report("CAPTURE", book(1_000, noon), 1_000, "TRY");
        deliverFile();

        assertThat(reconciliation.run(day)).isEqualTo(Result.COMPLETED);
        assertThat(differences.of(day)).containsExactlyInAnyOrder(
                new Difference(Kind.MISSING_IN_LEDGER, "capture:" + unknown),
                new Difference(Kind.MISSING_AT_PROVIDER, "capture:" + unreported),
                new Difference(Kind.AMOUNT_MISMATCH, "capture:" + wrongAmount),
                new Difference(Kind.CURRENCY_MISMATCH, "capture:" + wrongCurrency),
                new Difference(Kind.DUPLICATE_AT_PROVIDER, "capture:" + twice));
    }

    /** All three are booked now, long after midnight. What counts is when the provider moved the money. */
    @Test
    void theDayIsDecidedByTheClockOfTheProvider() throws IOException {
        Instant midnight = day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        report("CAPTURE", book(1_000, midnight.minus(Duration.ofMillis(1))), 1_000, "TRY");
        book(1_000, midnight);
        book(1_000, day.atStartOfDay().toInstant(ZoneOffset.UTC).minusMillis(1));
        deliverFile();
        reconciliation.run(day);
        assertThat(differences.of(day)).isEmpty();
    }

    @Test
    void halfAFileIsRefusedBeforeAnythingIsLoaded() throws IOException {
        report("CAPTURE", book(1_000, noon), 1_000, "TRY");
        report("CAPTURE", book(1_000, noon), 1_000, "TRY");
        deliverFile();
        Path path = path();
        List<String> complete = Files.readAllLines(path);
        Files.write(path, complete.subList(0, 2));
        assertThat(reconciliation.run(day)).isEqualTo(Result.FAILED);
        assertThat(loaded()).isZero();

        // The rest of the file arrives, and the next look at the directory is enough.
        Files.write(path, complete);
        assertThat(reconciliation.run(day)).isEqualTo(Result.COMPLETED);
        assertThat(differences.of(day)).isEmpty();
    }

    @Test
    void theFileOfAnotherDayIsRefused() throws IOException {
        Files.writeString(path(), "HEADER," + day.minusDays(1) + "\nTRAILER,0\n");
        assertThat(reconciliation.run(day)).isEqualTo(Result.FAILED);
    }

    @Test
    void anUnreadableLineStopsTheJobAndAnExchangedFileIsNotMixedIn() throws IOException {
        for (int i = 0; i < 5; i++) {
            report("CAPTURE", book(1_000, noon), 1_000, "TRY");
        }
        file.set(4, "not a settlement line");
        deliverFile();
        assertThat(reconciliation.run(day)).isEqualTo(Result.FAILED);
        assertThat(loaded()).as("two chunks of two were committed").isEqualTo(4);

        file.set(4, UUID.randomUUID() + ",CAPTURE," + UUID.randomUUID() + ",1,TRY");
        deliverFile();
        assertThat(reconciliation.run(day)).isEqualTo(Result.FAILED);
        assertThat(loaded()).isEqualTo(4);
        assertThat(differences.of(day)).isEmpty();
    }

    @Test
    void withoutAFileNothingHappens() {
        assertThat(reconciliation.run(day)).isEqualTo(Result.NO_FILE);
    }

    private UUID book(long amount, Instant processedAt) {
        UUID operation = UUID.randomUUID();
        ledger.post(Entries.capture(operation, UUID.randomUUID(), merchant, Currency.TRY, amount, 0).processedAt(processedAt));
        return operation;
    }

    private void report(String type, UUID reference, long amount, String currency) {
        file.add(UUID.randomUUID() + "," + type + "," + reference + "," + amount + "," + currency);
    }

    private void deliverFile() throws IOException {
        Files.writeString(path(), "HEADER," + day + "\n" + String.join("\n", file) + "\nTRAILER," + file.size() + "\n");
    }

    private Path path() {
        return directory.resolve("settlement-" + day + ".csv");
    }

    private long loaded() {
        return jdbc.queryForObject("SELECT count(*) FROM settlement_line WHERE file_date = ?", Long.class, day);
    }
}
