package io.pikepayment.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.InvalidProtocolBufferException;
import io.pikepayment.contracts.messages.v1.LedgerCommand;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.contracts.messages.v1.PostRefund;
import io.pikepayment.contracts.messages.v1.ReleaseRefund;
import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.AccountType;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.messaging.Consumers;
import io.pikepayment.ledger.messaging.LedgerCommands;
import io.pikepayment.ledger.store.Ledger;
import io.pikepayment.ledger.store.LedgerAudit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class LedgerCommandsIT extends PostgresTest {

    @Autowired
    LedgerCommands commands;
    @Autowired
    Ledger ledger;
    @Autowired
    LedgerAudit audit;
    @Autowired
    JdbcTemplate jdbc;

    private final UUID merchant = UUID.randomUUID();
    private final PostCapture capture = PostCapture.newBuilder().setOperationId(UUID.randomUUID().toString())
            .setPaymentId(UUID.randomUUID().toString()).setMerchantId(merchant.toString()).setCurrency("TRY")
            .setAmount(10_000).setCommission(275).build();

    @Test
    void aRedeliveredMessageIsIgnored() throws Exception {
        UUID messageId = UUID.randomUUID();
        long before = answers();
        commands.process(messageId, wrap(capture));
        commands.process(messageId, wrap(capture));
        assertThat(balance()).isEqualTo(9_725);
        assertThat(answers() - before).isEqualTo(1);
    }

    /** The inbox cannot catch this one, because the message id is new. The reference of the entry does. */
    @Test
    void theSameEventInANewMessageIsBookedOnceAndAnsweredAgain() throws Exception {
        commands.process(UUID.randomUUID(), wrap(capture));
        commands.process(UUID.randomUUID(), wrap(capture));
        assertThat(balance()).isEqualTo(9_725);
    }

    @Test
    void contradictingAndBrokenMessagesAreRecognizedAsHopeless() throws Exception {
        commands.process(UUID.randomUUID(), wrap(capture));
        byte[] other = wrap(capture.toBuilder().setAmount(1).setCommission(0).build());
        assertThatThrownBy(() -> commands.process(UUID.randomUUID(), other)).isInstanceOf(Consumers.PoisonMessageException.class);
        assertThatThrownBy(() -> commands.process(UUID.randomUUID(), new byte[] {1, 2, 3})).isInstanceOf(InvalidProtocolBufferException.class);
        assertThat(balance()).isEqualTo(9_725);
    }

    @Test
    void aRefundUsesTheReservedMoney() throws Exception {
        commands.process(UUID.randomUUID(), wrap(capture));
        UUID refund = UUID.randomUUID();
        ledger.post(Entries.reserveRefund(refund, UUID.fromString(capture.getPaymentId()), merchant, Currency.TRY, 9_725));
        assertThat(balance()).isZero();

        commands.process(UUID.randomUUID(), LedgerCommand.newBuilder().setPostRefund(PostRefund.newBuilder()
                .setRefundId(refund.toString()).setPaymentId(capture.getPaymentId()).setMerchantId(merchant.toString())
                .setCurrency("TRY").setAmount(10_000).setCommission(275)).build().toByteArray());
        assertThat(balance()).isZero();
        assertThat(reserved()).isZero();
        assertThat(audit.run().clean()).isTrue();
    }

    @Test
    void aReleasedReservationGoesBackToTheMerchantOnce() throws Exception {
        commands.process(UUID.randomUUID(), wrap(capture));
        UUID refund = UUID.randomUUID();
        ledger.post(Entries.reserveRefund(refund, UUID.fromString(capture.getPaymentId()), merchant, Currency.TRY, 5_000));
        byte[] release = LedgerCommand.newBuilder().setReleaseRefund(ReleaseRefund.newBuilder()
                .setRefundId(refund.toString()).setPaymentId(capture.getPaymentId()).setMerchantId(merchant.toString())
                .setCurrency("TRY").setReserved(5_000)).build().toByteArray();
        commands.process(UUID.randomUUID(), release);
        commands.process(UUID.randomUUID(), release);
        assertThat(balance()).isEqualTo(9_725);
        assertThat(reserved()).isZero();
    }

    @Test
    void anUnknownCommandIsNotSwallowed() {
        assertThatThrownBy(() -> commands.process(UUID.randomUUID(), new byte[0])).hasMessageContaining("unknown ledger command");
    }

    private static byte[] wrap(PostCapture command) {
        return LedgerCommand.newBuilder().setPostCapture(command).build().toByteArray();
    }

    private long reserved() {
        return ledger.balance(Account.merchant(AccountType.REFUND_RESERVE, merchant, Currency.TRY));
    }

    private long balance() {
        return ledger.balance(Account.merchant(AccountType.MERCHANT_PAYABLE, merchant, Currency.TRY));
    }

    private long answers() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox", Long.class);
    }
}
