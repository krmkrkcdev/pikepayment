package io.pikepayment.payment.messaging;

import java.time.Duration;
import java.util.List;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Exchanges are declared by everyone, a queue only by the service that reads it. */
@Configuration
@EnableScheduling
public class Topology {

    public static final String EXCHANGE = "pikepayment";
    public static final String DEAD_LETTERS = "pikepayment.dead-letters";
    /** Commands from this service to itself: the steps of the saga. */
    public static final String PAYMENT_COMMANDS = "payment.commands";
    public static final String PAYMENT_LEDGER_EVENTS = "payment.ledger-events";
    public static final String PAYMENT_WEBHOOKS = "payment.webhooks";
    public static final String LEDGER_COMMANDS = "ledger.commands";

    private static final Duration FIRST_RETRY = Duration.ofSeconds(1);
    private static final Duration LONGEST_RETRY = Duration.ofMinutes(1);
    private static final int DELIVERY_LIMIT = 20;

    @Bean
    Declarables queues() {
        DirectExchange exchange = new DirectExchange(EXCHANGE);
        DirectExchange deadLetters = new DirectExchange(DEAD_LETTERS);
        List<Declarable> all = new java.util.ArrayList<>(List.of(exchange, deadLetters));
        for (String name : List.of(PAYMENT_COMMANDS, PAYMENT_LEDGER_EVENTS, PAYMENT_WEBHOOKS)) {
            Queue queue = queue(name, DELIVERY_LIMIT, FIRST_RETRY, LONGEST_RETRY);
            Queue dead = QueueBuilder.durable(name + ".dead").quorum().build();
            Binding toQueue = BindingBuilder.bind(queue).to(exchange).with(name);
            Binding toDead = BindingBuilder.bind(dead).to(deadLetters).with(name);
            all.addAll(List.of(queue, dead, toQueue, toDead));
        }
        return new Declarables(all);
    }

    static Queue queue(String name, int deliveryLimit, Duration firstRetry, Duration longestRetry) {
        return QueueBuilder.durable(name)
                .quorum()
                .deliveryLimit(deliveryLimit)
                // Delay between attempts, done by the queue itself (RabbitMQ 4.3+).
                .withArgument("x-delayed-retry-type", "all")
                .withArgument("x-delayed-retry-min", firstRetry.toMillis())
                .withArgument("x-delayed-retry-max", longestRetry.toMillis())
                .deadLetterExchange(DEAD_LETTERS)
                .deadLetterRoutingKey(name)
                // The queue waits for a confirm from the dead letter queue before it drops its own copy.
                .withArgument("x-dead-letter-strategy", "at-least-once")
                .withArgument("x-overflow", "reject-publish")
                .build();
    }
}
