package io.pikepayment.payment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@ConditionalOnBooleanProperty(name = "payment.recovery.enabled", matchIfMissing = true)
class RecoverySchedule {

    private final Recovery recovery;

    RecoverySchedule(Recovery recovery) {
        this.recovery = recovery;
    }

    @Scheduled(fixedDelayString = "${payment.recovery.poll-interval}")
    void resolveOverdue() {
        recovery.resolveOverdue();
    }

    @Scheduled(fixedDelayString = "${payment.recovery.poll-interval}")
    void executeOrphans() {
        recovery.executeOrphans();
    }

    @Scheduled(fixedDelayString = "${payment.recovery.poll-interval}")
    void reserveAgain() {
        recovery.reserveAgain();
    }
}
