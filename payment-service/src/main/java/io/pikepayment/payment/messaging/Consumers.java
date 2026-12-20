package io.pikepayment.payment.messaging;

import com.google.protobuf.InvalidProtocolBufferException;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;

/**
 * Answers the broker by hand, and only after the work is committed.
 *
 * <ul>
 *   <li>success: ack
 *   <li>a problem that may pass: back to the queue. The queue delays the next delivery, longer each time, and moves
 *       the message to the dead letter queue when the delivery limit is reached
 *   <li>a problem that cannot pass: straight to the dead letter queue
 * </ul>
 */
public final class Consumers {

    private static final Logger log = LoggerFactory.getLogger(Consumers.class);

    @FunctionalInterface
    public interface Work {
        void accept(UUID messageId, byte[] payload) throws InvalidProtocolBufferException;
    }

    /** Trying again cannot help. */
    public static class PoisonMessageException extends RuntimeException {
        public PoisonMessageException(Throwable cause) {
            super(cause);
        }
    }

    private Consumers() {
    }

    public static void handle(Message message, Channel channel, Work work) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        String id = message.getMessageProperties().getMessageId();
        try {
            work.accept(UUID.fromString(id), message.getBody());
        } catch (InvalidProtocolBufferException | IllegalArgumentException | NullPointerException | PoisonMessageException e) {
            log.error("message {} cannot be processed, moving it to the dead letter queue", id, e);
            channel.basicReject(tag, false);
            return;
        } catch (RuntimeException e) {
            log.warn("message {} failed, it will be delivered again: {}", id, e.toString());
            channel.basicReject(tag, true);
            return;
        }
        channel.basicAck(tag, false);
    }
}
