package io.pikepayment.payment;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.messaging.Topology;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The numbers that tell whether money is stuck. Sampled, so that reading a metric never waits for a database or broker. */
@Component
class BusinessMetrics {

    private static final List<String> UNRESOLVED_PAYMENTS = List.of(PaymentStatus.AUTHORIZATION_UNKNOWN.name(),
            PaymentStatus.CAPTURE_UNKNOWN.name(), PaymentStatus.VOID_UNKNOWN.name(), PaymentStatus.MANUAL_REVIEW.name());
    private static final List<String> UNRESOLVED_REFUNDS = List.of(RefundStatus.REFUND_UNKNOWN.name(), RefundStatus.MANUAL_REVIEW.name());
    private static final List<String> QUEUES = List.of(Topology.PAYMENT_COMMANDS, Topology.PAYMENT_LEDGER_EVENTS, Topology.PAYMENT_WEBHOOKS);

    private final JdbcTemplate jdbc;
    private final AmqpAdmin broker;
    private final MeterRegistry registry;
    private final Map<String, Double> values = new ConcurrentHashMap<>();

    BusinessMetrics(JdbcTemplate jdbc, AmqpAdmin broker, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.broker = broker;
        this.registry = registry;
    }

    @Scheduled(fixedDelayString = "${payment.metrics-interval}")
    void sample() {
        countByStatus("payments.unresolved", UNRESOLVED_PAYMENTS, """
                SELECT status, count(*) FROM payment
                WHERE status IN ('AUTHORIZATION_UNKNOWN', 'CAPTURE_UNKNOWN', 'VOID_UNKNOWN', 'MANUAL_REVIEW') GROUP BY status""");
        countByStatus("refunds.unresolved", UNRESOLVED_REFUNDS,
                "SELECT status, count(*) FROM refund WHERE status IN ('REFUND_UNKNOWN', 'MANUAL_REVIEW') GROUP BY status");
        set("outbox.pending", "service", "payment", jdbc.queryForObject("SELECT count(*) FROM outbox", Double.class));
        for (String queue : QUEUES) {
            set("queue.depth", "queue", queue, depth(queue));
            set("queue.depth", "queue", queue + ".dead", depth(queue + ".dead"));
        }
    }

    private void countByStatus(String name, List<String> statuses, String sql) {
        Map<String, Double> counts = new HashMap<>();
        jdbc.query(sql, rs -> {
            counts.put(rs.getString(1), rs.getDouble(2));
        });
        // A status without rows must become 0 again, not keep its last value.
        statuses.forEach(status -> set(name, "status", status, counts.getOrDefault(status, 0.0)));
    }

    /** NaN, and not 0, if the broker cannot be asked: "unknown" must not look like "empty". */
    private double depth(String queue) {
        try {
            QueueInformation info = broker.getQueueInfo(queue);
            return info == null ? Double.NaN : info.getMessageCount();
        } catch (AmqpException e) {
            return Double.NaN;
        }
    }

    private void set(String name, String tag, String tagValue, double value) {
        String key = name + "|" + tagValue;
        if (values.put(key, value) == null) {
            Gauge.builder(name, () -> values.get(key)).tag(tag, tagValue).register(registry);
        }
    }
}
