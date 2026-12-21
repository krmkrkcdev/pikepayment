package io.pikepayment.payment.webhook;

import io.pikepayment.contracts.messages.v1.DeliverWebhook;
import io.pikepayment.payment.messaging.Outbox;
import io.pikepayment.payment.messaging.Topology;
import io.pikepayment.payment.security.Hashes;
import io.pikepayment.payment.security.SecretBox;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Tells merchants about results: signed, at least once, with growing pauses between attempts. */
@Service
public class Webhooks {

    /** Pause before attempt 2, 3, ... After the last one the event waits for a manual resend. */
    static final List<Duration> PAUSES = List.of(Duration.ofSeconds(10), Duration.ofMinutes(1), Duration.ofMinutes(5),
            Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(6), Duration.ofHours(12));

    public record Event(UUID id, UUID merchantId, String type, String body, String status, int attempts, String lastResult) {
    }

    private record Target(String url, byte[] secret) {
    }

    private final JdbcTemplate jdbc;
    private final Outbox outbox;
    private final WebhookSender sender;
    private final SecretBox secrets;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public Webhooks(JdbcTemplate jdbc, Outbox outbox, WebhookSender sender, SecretBox secrets, TransactionTemplate transaction, Clock clock) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.sender = sender;
        this.secrets = secrets;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void announce(UUID merchantId, String type, String body) {
        if (target(merchantId).isEmpty()) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO webhook_event (id, merchant_id, type, body) VALUES (?, ?, ?, ?)", id, merchantId, type, body);
        plan(id, 0, null);
    }

    /** The attempt number in the command must match the event, so a command that arrives twice sends once. */
    public void deliver(UUID eventId, int attempt) {
        Event event = find(eventId).orElseThrow(() -> new IllegalArgumentException("no webhook event " + eventId));
        Optional<Target> target = target(event.merchantId());
        if (!event.status().equals("PENDING") || event.attempts() != attempt || target.isEmpty()) {
            return;
        }
        long timestamp = clock.instant().getEpochSecond();
        String signature = "t=" + timestamp + ",v1=" + Hashes.hmacSha256(secrets.open(target.get().secret()), timestamp + "." + event.body());
        WebhookSender.Result result = sender.send(target.get().url(), event.id(), signature, event.body());

        transaction.executeWithoutResult(tx -> {
            String status = result.accepted() ? "DELIVERED" : attempt < PAUSES.size() ? "PENDING" : "EXHAUSTED";
            int updated = jdbc.update("""
                    UPDATE webhook_event SET status = ?, attempts = attempts + 1, last_result = ?
                    WHERE id = ? AND status = 'PENDING' AND attempts = ?""", status, result.description(), eventId, attempt);
            if (updated == 1 && status.equals("PENDING")) {
                plan(eventId, attempt + 1, clock.instant().plus(PAUSES.get(attempt)));
            }
        });
    }

    /** Starts over, whatever the state. The merchant may therefore see an event twice and has to check its id. */
    public boolean resend(UUID merchantId, UUID eventId) {
        return transaction.execute(tx -> {
            int updated = jdbc.update("UPDATE webhook_event SET status = 'PENDING', attempts = 0 WHERE id = ? AND merchant_id = ?", eventId, merchantId);
            if (updated == 1) {
                plan(eventId, 0, null);
            }
            return updated == 1;
        });
    }

    public List<Event> latest(UUID merchantId) {
        return jdbc.query("""
                SELECT id, merchant_id, type, body, status, attempts, last_result FROM webhook_event
                WHERE merchant_id = ? ORDER BY created_at DESC LIMIT 50""", Webhooks::map, merchantId);
    }

    private Optional<Event> find(UUID id) {
        return jdbc.query("SELECT id, merchant_id, type, body, status, attempts, last_result FROM webhook_event WHERE id = ?",
                Webhooks::map, id).stream().findFirst();
    }

    private void plan(UUID eventId, int attempt, Instant when) {
        outbox.addDelayed(Topology.EXCHANGE, Topology.PAYMENT_WEBHOOKS,
                DeliverWebhook.newBuilder().setEventId(eventId.toString()).setAttempt(attempt).build(), when);
    }

    private Optional<Target> target(UUID merchantId) {
        return jdbc.query("SELECT webhook_url, webhook_secret FROM merchant WHERE id = ? AND webhook_url IS NOT NULL",
                (rs, n) -> new Target(rs.getString(1), rs.getBytes(2)), merchantId).stream().findFirst();
    }

    private static Event map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Event(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getInt(6), rs.getString(7));
    }
}
