package io.pikepayment.ledger.reconciliation;

import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Looks for files of finished days. Files may come late, and an interrupted job is picked up here as well. */
@Component
@ConditionalOnBooleanProperty(name = "reconciliation.enabled", matchIfMissing = true)
class ReconciliationSchedule {

    private final Reconciliation reconciliation;
    private final ReconciliationProperties properties;

    ReconciliationSchedule(Reconciliation reconciliation, ReconciliationProperties properties) {
        this.reconciliation = reconciliation;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${reconciliation.interval}")
    void run() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (int days = properties.daysBack(); days >= 1; days--) {
            reconciliation.run(today.minusDays(days));
        }
    }
}
