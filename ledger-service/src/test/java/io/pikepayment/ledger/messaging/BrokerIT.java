package io.pikepayment.ledger.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.LedgerCommand;
import io.pikepayment.contracts.messages.v1.LedgerEvent;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.ledger.PostgresTest;
import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.AccountType;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.store.Ledger;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** What only a real broker can show: routing, confirms, delayed retries, dead letters and a restart. */
@TestPropertySource(properties = {"messaging.relay-enabled=true", "spring.rabbitmq.listener.simple.auto-startup=true"})
class BrokerIT extends PostgresTest {

    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");

    static {
        RABBIT.start();
    }

    @DynamicPropertySource
    static void broker(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @Autowired
    RabbitTemplate rabbit;
    @Autowired
    AmqpAdmin admin;
    @Autowired
    Ledger ledger;
    @Autowired
    Outbox outbox;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    JdbcTemplate jdbc;

    private final UUID merchant = UUID.randomUUID();

    @Test
    void aCommandIsBookedAndAnsweredOnceAlthoughItArrivesTwice() throws Exception {
        declarePaymentQueue();
        PostCapture command = command();
        Message message = message(wrap(command).toByteArray());
        rabbit.send(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, message);
        rabbit.send(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, message);

        CapturePosted answer = LedgerEvent.parseFrom(receiveAnswerTo(command).getBody()).getCapturePosted();
        assertThat(answer.getOperationId()).isEqualTo(command.getOperationId());
        await(() -> depth(Topology.LEDGER_COMMANDS) == 0);
        assertThat(balance()).isEqualTo(9_725);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM journal_entry WHERE payment_id = ?", Long.class,
                UUID.fromString(command.getPaymentId()))).isEqualTo(1);
    }

    @Test
    void aMessageThatCanNeverSucceedGoesStraightToTheDeadLetterQueue() {
        Message broken = message(new byte[] {1, 2, 3});
        rabbit.send(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, broken);
        Message dead = rabbit.receive(Topology.LEDGER_COMMANDS + ".dead", 20_000);
        assertThat(dead).isNotNull();
        assertThat(dead.getMessageProperties().getMessageId()).isEqualTo(broken.getMessageProperties().getMessageId());
    }

    /** The retry rules of the queue itself: wait between attempts, then give up into the dead letter queue. */
    @Test
    void aFailingMessageIsDelayedBetweenAttemptsAndFinallyDeadLettered() {
        String name = "retry-" + UUID.randomUUID();
        DirectExchange deadLetters = new DirectExchange(Topology.DEAD_LETTERS);
        Queue dead = QueueBuilder.durable(name + ".dead").quorum().build();
        admin.declareQueue(Topology.queue(name, 2, Duration.ofMillis(300), Duration.ofSeconds(1)));
        admin.declareQueue(dead);
        admin.declareBinding(BindingBuilder.bind(dead).to(deadLetters).with(name));
        rabbit.send("", name, message(new byte[0]));

        int[] attempts = {0};
        long start = System.nanoTime();
        await(() -> {
            rabbit.execute(channel -> {
                var delivery = channel.basicGet(name, false);
                if (delivery != null) {
                    attempts[0]++;
                    channel.basicReject(delivery.getEnvelope().getDeliveryTag(), true);
                }
                return null;
            });
            return depth(dead.getName()) == 1;
        });
        assertThat(attempts[0]).isEqualTo(3); // the first delivery and two more
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofMillis(600));
    }

    @Test
    void aMessageWithoutAQueueStaysInTheOutboxUntilThereIsOne() {
        String key = "late-" + UUID.randomUUID();
        transaction.executeWithoutResult(tx -> outbox.add(Topology.EXCHANGE, key, command()));
        await(() -> jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = ?", Long.class, key) == 1);

        Queue queue = QueueBuilder.durable(key).quorum().build();
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(new DirectExchange(Topology.EXCHANGE)).with(key));
        assertThat(rabbit.receive(key, 20_000)).isNotNull();
    }

    @Test
    void aBrokerRestartLosesNothing() throws Exception {
        declarePaymentQueue();
        PostCapture command = command();
        RABBIT.execInContainer("rabbitmqctl", "stop_app");
        transaction.executeWithoutResult(tx -> outbox.add(Topology.EXCHANGE, Topology.LEDGER_COMMANDS, wrap(command)));
        assertThat(RABBIT.execInContainer("rabbitmqctl", "start_app").getExitCode()).isZero();
        await(() -> balance() == 9_725);
    }

    private PostCapture command() {
        return PostCapture.newBuilder().setOperationId(UUID.randomUUID().toString()).setPaymentId(UUID.randomUUID().toString())
                .setMerchantId(merchant.toString()).setCurrency("TRY").setAmount(10_000).setCommission(275).build();
    }

    private static LedgerCommand wrap(PostCapture command) {
        return LedgerCommand.newBuilder().setPostCapture(command).build();
    }

    private static Message message(byte[] body) {
        return MessageBuilder.withBody(body).setMessageId(UUID.randomUUID().toString()).build();
    }

    /** Normally declared by the payment service, which reads it. */
    private void declarePaymentQueue() {
        Queue queue = QueueBuilder.durable(Topology.PAYMENT_LEDGER_EVENTS).quorum().build();
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(new DirectExchange(Topology.EXCHANGE)).with(Topology.PAYMENT_LEDGER_EVENTS));
    }

    private Message receiveAnswerTo(PostCapture command) throws Exception {
        for (Message m = rabbit.receive(Topology.PAYMENT_LEDGER_EVENTS, 20_000); m != null; m = rabbit.receive(Topology.PAYMENT_LEDGER_EVENTS, 20_000)) {
            if (LedgerEvent.parseFrom(m.getBody()).getCapturePosted().getOperationId().equals(command.getOperationId())) {
                return m;
            }
        }
        throw new AssertionError("no answer");
    }

    private long balance() {
        return ledger.balance(Account.merchant(AccountType.MERCHANT_PAYABLE, merchant, Currency.TRY));
    }

    private long depth(String queue) {
        var info = admin.getQueueInfo(queue);
        return info == null ? -1 : info.getMessageCount();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
