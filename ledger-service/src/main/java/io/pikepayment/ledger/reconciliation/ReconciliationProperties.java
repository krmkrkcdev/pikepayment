package io.pikepayment.ledger.reconciliation;

import java.nio.file.Path;
import java.time.LocalDate;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param directory where the provider's files arrive as settlement-2026-12-19.csv
 * @param daysBack  how many past days are checked for a file that has not been reconciled
 */
@ConfigurationProperties("reconciliation")
public record ReconciliationProperties(@DefaultValue("settlements") Path directory, @DefaultValue("3") int daysBack,
                                       @DefaultValue("5000") int chunkSize) {

    Path file(LocalDate date) {
        return directory.resolve("settlement-" + date + ".csv");
    }
}
