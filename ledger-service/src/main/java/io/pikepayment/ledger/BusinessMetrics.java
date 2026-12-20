package io.pikepayment.ledger;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.pikepayment.ledger.messaging.Topology;
import io.pikepayment.ledger.reconciliation.Differences;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sampled, so that reading a metric never waits for a database or broker. */
@Component
class BusinessMetrics {

    private final JdbcTemplate jdbc;
    private final AmqpAdmin broker;
    private final MeterRegistry registry;
    private final Map<String, Double> values = new ConcurrentHashMap<>();

    BusinessMetrics(JdbcTemplate jdbc, AmqpAdmin broker, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.broker = broker;
        this.registry = registry;
    }

    @Scheduled(fixedDelayString = "${ledger.metrics-interval}")
    void sample() {
        Map<String, Double> found = new HashMap<>();
        jdbc.query("""
                SELECT kind, count(*) FROM reconciliation_difference
                WHERE file_date = (SELECT max(file_date) FROM settlement_line) GROUP BY kind""", rs -> {
            found.put(rs.getString(1), rs.getDouble(2));
        });
        for (Differences.Kind kind : Differences.Kind.values()) {
            set("reconciliation.differences", "kind", kind.name(), found.getOrDefault(kind.name(), 0.0));
        }
        set("outbox.pending", "service", "ledger", jdbc.queryForObject("SELECT count(*) FROM outbox", Double.class));
        set("queue.depth", "queue", Topology.LEDGER_COMMANDS, depth(Topology.LEDGER_COMMANDS));
        set("queue.depth", "queue", Topology.LEDGER_COMMANDS + ".dead", depth(Topology.LEDGER_COMMANDS + ".dead"));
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
