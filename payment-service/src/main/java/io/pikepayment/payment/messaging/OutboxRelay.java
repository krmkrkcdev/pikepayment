package io.pikepayment.payment.messaging;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves messages from the outbox to the broker. A row is deleted only after the broker confirmed the message, so a
 * crash in between sends it twice, never zero times. SKIP LOCKED lets several instances share the work.
 */
@Component
@ConditionalOnBooleanProperty(name = "messaging.relay-enabled", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;
    private static final long CONFIRM_TIMEOUT_SECONDS = 5;

    private record Row(long seq, UUID id, String exchange, String routingKey, byte[] payload, OffsetDateTime deliverAt, String traceparent) {
    }

    private record Sent(Row row, CorrelationData confirm) {
    }

    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transaction;

    public OutboxRelay(JdbcTemplate jdbc, RabbitTemplate rabbit, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.transaction = transaction;
    }

    @Scheduled(fixedDelayString = "${messaging.relay-interval}")
    public void relay() {
        try {
            while (transaction.execute(tx -> relayBatch()) == BATCH) {
                // a full batch was confirmed: there is probably more
            }
        } catch (AmqpException e) {
            log.warn("broker not reachable, messages stay in the outbox: {}", e.getMessage());
        }
    }

    /** Returns the number of confirmed messages. */
    private int relayBatch() {
        List<Row> rows = jdbc.query("""
                SELECT seq, id, exchange, routing_key, payload, deliver_at, traceparent FROM outbox ORDER BY seq LIMIT ? FOR UPDATE SKIP LOCKED""",
                (rs, n) -> new Row(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getBytes(5),
                        rs.getObject(6, OffsetDateTime.class), rs.getString(7)), BATCH);
        // Send everything first and wait afterwards: one round trip for the batch, not one per message.
        List<Sent> sent = new ArrayList<>(rows.size());
        for (Row row : rows) {
            CorrelationData confirm = new CorrelationData(row.id().toString());
            rabbit.send(row.exchange(), row.routingKey(), toMessage(row), confirm);
            sent.add(new Sent(row, confirm));
        }
        List<Object[]> confirmed = sent.stream().filter(OutboxRelay::isStored).map(s -> new Object[] {s.row().seq()}).toList();
        jdbc.batchUpdate("DELETE FROM outbox WHERE seq = ?", confirmed);
        return confirmed.size();
    }

    private static Message toMessage(Row row) {
        MessageBuilder message = MessageBuilder.withBody(row.payload());
        message.setMessageId(row.id().toString()).setContentType("application/x-protobuf").setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        if (row.deliverAt() != null) {
            // Quorum queues hold such a message back until this time (RabbitMQ 4.4+).
            message.setHeader("x-opt-delivery-time", row.deliverAt().toInstant().toEpochMilli());
        }
        if (row.traceparent() != null) {
            // The listener on the other side goes on with this trace.
            message.setHeader(CurrentTrace.HEADER, row.traceparent());
        }
        return message.build();
    }

    /** A confirm alone is not enough: the broker also confirms a message that it could not route and returned. */
    private static boolean isStored(Sent sent) {
        try {
            boolean stored = sent.confirm().getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS).ack()
                    && sent.confirm().getReturned() == null;
            if (!stored) {
                log.warn("message {} to {} was not stored, it will be sent again", sent.row().id(), sent.row().routingKey());
            }
            return stored;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException e) {
            log.warn("no confirm for message {}, it will be sent again", sent.row().id());
            return false;
        }
    }
}
