package io.pikepayment.payment.messaging;

import com.google.protobuf.MessageLite;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Sending a message means writing it down next to the change it announces: both are committed, or neither is. */
@Repository
public class Outbox {

    private final JdbcTemplate jdbc;
    private final CurrentTrace trace;

    public Outbox(JdbcTemplate jdbc, CurrentTrace trace) {
        this.jdbc = jdbc;
        this.trace = trace;
    }

    /** MANDATORY: without a surrounding transaction the guarantee would be gone, so that is an error. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String exchange, String routingKey, MessageLite message) {
        addDelayed(exchange, routingKey, message, null);
    }

    /** @param deliverAt when consumers may see the message, or null for at once. The queue does the waiting. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void addDelayed(String exchange, String routingKey, MessageLite message, Instant deliverAt) {
        jdbc.update("INSERT INTO outbox (id, exchange, routing_key, payload, deliver_at, traceparent) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), exchange, routingKey, message.toByteArray(),
                deliverAt == null ? null : deliverAt.atOffset(ZoneOffset.UTC), trace.header());
    }
}
