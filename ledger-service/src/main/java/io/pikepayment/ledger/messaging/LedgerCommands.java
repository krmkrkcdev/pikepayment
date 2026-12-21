package io.pikepayment.ledger.messaging;

import com.google.protobuf.InvalidProtocolBufferException;
import com.rabbitmq.client.Channel;
import io.pikepayment.contracts.messages.v1.CapturePosted;
import io.pikepayment.contracts.messages.v1.LedgerCommand;
import io.pikepayment.contracts.messages.v1.LedgerEvent;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.contracts.messages.v1.PostRefund;
import io.pikepayment.contracts.messages.v1.RefundPosted;
import io.pikepayment.contracts.messages.v1.ReleaseRefund;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.domain.EntryKind;
import io.pikepayment.ledger.domain.ReferenceConflictException;
import io.pikepayment.ledger.store.Ledger;
import java.io.IOException;
import java.time.Instant;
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
        Consumers.handle(message, channel, this::process);
    }

    /** The inbox row, the entry and the answer are one transaction. */
    public void process(UUID messageId, byte[] payload) throws InvalidProtocolBufferException {
        LedgerCommand command = LedgerCommand.parseFrom(payload);
        try {
            transaction.executeWithoutResult(tx -> {
                if (!inbox.firstTime(messageId)) {
                    return;
                }
                switch (command.getCommandCase()) {
                    case POST_CAPTURE -> postCapture(command.getPostCapture());
                    case POST_REFUND -> postRefund(command.getPostRefund());
                    case RELEASE_REFUND -> releaseRefund(command.getReleaseRefund());
                    // A newer sender may know commands that this version does not. The dead letter queue keeps it.
                    case COMMAND_NOT_SET -> throw new IllegalArgumentException("unknown ledger command");
                }
            });
        } catch (ReferenceConflictException e) {
            throw new Consumers.PoisonMessageException(e);
        }
    }

    private void postCapture(PostCapture c) {
        ledger.post(Entries.capture(UUID.fromString(c.getOperationId()), UUID.fromString(c.getPaymentId()),
                UUID.fromString(c.getMerchantId()), Currency.valueOf(c.getCurrency()), c.getAmount(), c.getCommission())
                .processedAt(Instant.ofEpochMilli(c.getProcessedAt())));
        answer(LedgerEvent.newBuilder().setCapturePosted(
                CapturePosted.newBuilder().setOperationId(c.getOperationId()).setPaymentId(c.getPaymentId())));
    }

    private void postRefund(PostRefund c) {
        ledger.post(Entries.refund(UUID.fromString(c.getRefundId()), UUID.fromString(c.getPaymentId()),
                UUID.fromString(c.getMerchantId()), Currency.valueOf(c.getCurrency()), c.getAmount(), c.getCommission())
                .processedAt(Instant.ofEpochMilli(c.getProcessedAt())));
        answer(LedgerEvent.newBuilder().setRefundPosted(
                RefundPosted.newBuilder().setRefundId(c.getRefundId()).setPaymentId(c.getPaymentId())));
    }

    /** Nobody waits for this one, so there is no answer. */
    private void releaseRefund(ReleaseRefund c) {
        ledger.post(Entries.reserveRefund(UUID.fromString(c.getRefundId()), UUID.fromString(c.getPaymentId()),
                        UUID.fromString(c.getMerchantId()), Currency.valueOf(c.getCurrency()), c.getReserved())
                .reversal("refund-release:" + c.getRefundId(), EntryKind.REFUND_RELEASE));
    }

    private void answer(LedgerEvent.Builder event) {
        outbox.add(Topology.EXCHANGE, Topology.PAYMENT_LEDGER_EVENTS, event.build());
    }
}
