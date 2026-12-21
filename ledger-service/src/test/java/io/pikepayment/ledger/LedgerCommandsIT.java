package io.pikepayment.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.InvalidProtocolBufferException;
import io.pikepayment.contracts.messages.v1.PostCapture;
import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.AccountType;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.messaging.Consumers;
import io.pikepayment.ledger.messaging.LedgerCommands;
import io.pikepayment.ledger.store.Ledger;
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
    JdbcTemplate jdbc;

    private final UUID merchant = UUID.randomUUID();
    private final PostCapture capture = PostCapture.newBuilder().setOperationId(UUID.randomUUID().toString())
            .setPaymentId(UUID.randomUUID().toString()).setMerchantId(merchant.toString()).setCurrency("TRY")
            .setAmount(10_000).setCommission(275).build();

    @Test
    void aRedeliveredMessageIsIgnored() throws Exception {
        UUID messageId = UUID.randomUUID();
        long before = answers();
        commands.postCapture(messageId, capture.toByteArray());
        commands.postCapture(messageId, capture.toByteArray());
        assertThat(balance()).isEqualTo(9_725);
        assertThat(answers() - before).isEqualTo(1);
    }

    /** The inbox cannot catch this one, because the message id is new. The reference of the entry does. */
    @Test
    void theSameEventInANewMessageIsBookedOnceAndAnsweredAgain() throws Exception {
        commands.postCapture(UUID.randomUUID(), capture.toByteArray());
        commands.postCapture(UUID.randomUUID(), capture.toByteArray());
        assertThat(balance()).isEqualTo(9_725);
    }

    @Test
    void contradictingAndBrokenMessagesAreRecognizedAsHopeless() throws Exception {
        commands.postCapture(UUID.randomUUID(), capture.toByteArray());
        byte[] other = capture.toBuilder().setAmount(1).setCommission(0).build().toByteArray();
        assertThatThrownBy(() -> commands.postCapture(UUID.randomUUID(), other)).isInstanceOf(Consumers.PoisonMessageException.class);
        assertThatThrownBy(() -> commands.postCapture(UUID.randomUUID(), new byte[] {1, 2, 3})).isInstanceOf(InvalidProtocolBufferException.class);
        assertThat(balance()).isEqualTo(9_725);
    }

    private long balance() {
        return ledger.balance(Account.merchant(AccountType.MERCHANT_PAYABLE, merchant, Currency.TRY));
    }

    private long answers() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox", Long.class);
    }
}
