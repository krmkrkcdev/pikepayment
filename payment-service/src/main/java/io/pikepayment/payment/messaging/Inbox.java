package io.pikepayment.payment.messaging;

import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Remembers processed messages, because the broker delivers at least once, not exactly once. */
@Repository
public class Inbox {

    /** Far longer than a message can stay in a queue before it is dead-lettered. */
    private static final Duration KEEP = Duration.ofDays(7);

    private final JdbcTemplate jdbc;

    public Inbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** False if the message was processed before. Must share the transaction of the message's effect. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstTime(UUID messageId) {
        return jdbc.update("INSERT INTO inbox (message_id) VALUES (?) ON CONFLICT DO NOTHING", messageId) == 1;
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void forgetOldMessages() {
        jdbc.update("DELETE FROM inbox WHERE received_at < now() - make_interval(secs => ?)", KEEP.toSeconds());
    }
}
