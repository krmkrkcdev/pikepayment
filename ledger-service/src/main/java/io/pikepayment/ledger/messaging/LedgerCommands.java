package io.pikepayment.ledger.messaging;

import com.google.protobuf.InvalidProtocolBufferException;
import com.rabbitmq.client.Channel;
import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.domain.ReferenceConflictException;
import io.pikepayment.ledger.store.Ledger;
import java.io.IOException;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class LedgerCommands {

    private final Ledger ledger;
    private final Inbox inbox;
    private final Outbox outbox;
    private final TransactionTemplate transaction;

    public LedgerCommands(Ledger ledger, Inbox inbox, Outbox outbox, TransactionTemplate transaction) {
        this.ledger = ledger;
        this.inbox = inbox;
        this.outbox = outbox;
        this.transaction = transaction;
    }

    @RabbitListener(queues = Topology.LEDGER_COMMANDS)
    void receive(Message message, Channel channel) throws IOException {
        Consumers.handle(message, channel, this::postCapture);
    }

    /** The inbox row, the entry and the answer are one transaction. */
    public void postCapture(UUID messageId, byte[] payload) throws InvalidProtocolBufferException {
        PostCapture c = PostCapture.parseFrom(payload);
        UUID operationId = UUID.fromString(c.getOperationId());
        UUID paymentId = UUID.fromString(c.getPaymentId());
        try {
            transaction.executeWithoutResult(tx -> {
                if (!inbox.firstTime(messageId)) {
                    return;
                }
                ledger.post(Entries.capture(operationId, paymentId, UUID.fromString(c.getMerchantId()),
                        Currency.valueOf(c.getCurrency()), c.getAmount(), c.getCommission()));
                outbox.add(Topology.EXCHANGE, Topology.PAYMENT_LEDGER_EVENTS,
                        CapturePosted.newBuilder().setOperationId(c.getOperationId()).setPaymentId(c.getPaymentId()).build());
            });
        } catch (ReferenceConflictException e) {
            throw new Consumers.PoisonMessageException(e);
        }
    }
}
