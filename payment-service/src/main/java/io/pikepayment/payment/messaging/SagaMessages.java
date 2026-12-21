package io.pikepayment.payment.messaging;

import com.google.protobuf.InvalidProtocolBufferException;
import com.rabbitmq.client.Channel;
import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.ExecuteOperation;
import io.pikepayment.payment.Operations;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.PaymentStore;
import java.io.IOException;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class SagaMessages {

    private final Operations operations;
    private final PaymentStore store;
    private final Inbox inbox;
    private final TransactionTemplate transaction;

    public SagaMessages(Operations operations, PaymentStore store, Inbox inbox, TransactionTemplate transaction) {
        this.operations = operations;
        this.store = store;
        this.inbox = inbox;
        this.transaction = transaction;
    }

    @RabbitListener(queues = Topology.PAYMENT_COMMANDS)
    void command(Message message, Channel channel) throws IOException {
        Consumers.handle(message, channel, (id, payload) -> executeOperation(payload));
    }

    @RabbitListener(queues = Topology.PAYMENT_LEDGER_EVENTS)
    void ledgerEvent(Message message, Channel channel) throws IOException {
        Consumers.handle(message, channel, this::capturePosted);
    }

    /**
     * Needs no inbox: an operation leaves the PLANNED state once. An inbox row would even be harmful here, because it
     * would have to be committed before the provider call, which cannot be part of a transaction.
     */
    public void executeOperation(byte[] payload) throws InvalidProtocolBufferException {
        operations.execute(UUID.fromString(ExecuteOperation.parseFrom(payload).getOperationId()));
    }

    public void capturePosted(UUID messageId, byte[] payload) throws InvalidProtocolBufferException {
        UUID paymentId = UUID.fromString(CapturePosted.parseFrom(payload).getPaymentId());
        transaction.executeWithoutResult(tx -> {
            if (inbox.firstTime(messageId)) {
                Payment payment = store.lockPayment(paymentId);
                store.move(payment, PaymentStatus.COMPLETED, null);
            }
        });
    }
}
