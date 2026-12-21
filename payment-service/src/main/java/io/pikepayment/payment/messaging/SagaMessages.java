package io.pikepayment.payment.messaging;

import com.google.protobuf.InvalidProtocolBufferException;
import com.rabbitmq.client.Channel;
import io.pikepayment.contracts.messages.v1.DeliverWebhook;
import io.pikepayment.contracts.messages.v1.ExecuteOperation;
import io.pikepayment.contracts.messages.v1.LedgerEvent;
import io.pikepayment.payment.Announcements;
import io.pikepayment.payment.Operations;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.PaymentStore;
import io.pikepayment.payment.store.Refund;
import io.pikepayment.payment.store.RefundStore;
import io.pikepayment.payment.webhook.Webhooks;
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
    private final RefundStore refunds;
    private final Announcements announcements;
    private final Webhooks webhooks;
    private final Inbox inbox;
    private final TransactionTemplate transaction;

    public SagaMessages(Operations operations, PaymentStore store, RefundStore refunds, Announcements announcements,
                        Webhooks webhooks, Inbox inbox, TransactionTemplate transaction) {
        this.refunds = refunds;
        this.announcements = announcements;
        this.webhooks = webhooks;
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
        Consumers.handle(message, channel, this::ledgerReported);
    }

    /**
     * Needs no inbox: an operation leaves the PLANNED state once. An inbox row would even be harmful here, because it
     * would have to be committed before the provider call, which cannot be part of a transaction.
     */
    public void executeOperation(byte[] payload) throws InvalidProtocolBufferException {
        operations.execute(UUID.fromString(ExecuteOperation.parseFrom(payload).getOperationId()));
    }

    /** A slow merchant must not hold up payments, so webhooks have a queue and threads of their own. */
    @RabbitListener(queues = Topology.PAYMENT_WEBHOOKS, concurrency = "8")
    void webhook(Message message, Channel channel) throws IOException {
        Consumers.handle(message, channel, (id, payload) -> deliverWebhook(payload));
    }

    public void deliverWebhook(byte[] payload) throws InvalidProtocolBufferException {
        DeliverWebhook command = DeliverWebhook.parseFrom(payload);
        webhooks.deliver(UUID.fromString(command.getEventId()), command.getAttempt());
    }

    public void ledgerReported(UUID messageId, byte[] payload) throws InvalidProtocolBufferException {
        LedgerEvent event = LedgerEvent.parseFrom(payload);
        transaction.executeWithoutResult(tx -> {
            if (!inbox.firstTime(messageId)) {
                return;
            }
            switch (event.getEventCase()) {
                case CAPTURE_POSTED -> {
                    Payment payment = store.lockPayment(UUID.fromString(event.getCapturePosted().getPaymentId()));
                    // The ledger answers a repeated command again, in a message with a new id.
                    if (payment.status() == PaymentStatus.CAPTURED) {
                        store.move(payment, PaymentStatus.COMPLETED, null);
                        announcements.payment(store.payment(payment.id()).orElseThrow());
                    }
                }
                case REFUND_POSTED -> {
                    Payment payment = store.lockPayment(UUID.fromString(event.getRefundPosted().getPaymentId()));
                    Refund refund = refunds.find(UUID.fromString(event.getRefundPosted().getRefundId())).orElseThrow();
                    if (refund.status() == RefundStatus.REFUNDED) {
                        refunds.move(refund, RefundStatus.COMPLETED, null);
                        announcements.refund(payment, refunds.find(refund.id()).orElseThrow());
                    }
                }
                case EVENT_NOT_SET -> throw new IllegalArgumentException("unknown ledger event");
            }
        });
    }
}
