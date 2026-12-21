package io.pikepayment.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.AccountType;
import io.pikepayment.ledger.domain.Currency;
import io.pikepayment.ledger.domain.Entries;
import io.pikepayment.ledger.domain.EntryKind;
import io.pikepayment.ledger.domain.InsufficientBalanceException;
import io.pikepayment.ledger.domain.JournalEntry;
import io.pikepayment.ledger.domain.ReferenceConflictException;
import io.pikepayment.ledger.store.Ledger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The rules must hold even when the Java code is bypassed, so most of these tests talk to the database directly. */
class LedgerRulesIT extends PostgresTest {

    @Autowired
    Ledger ledger;

    private final UUID merchant = UUID.randomUUID();
    private final UUID payment = UUID.randomUUID();
    private final Account payable = Account.merchant(AccountType.MERCHANT_PAYABLE, merchant, Currency.TRY);

    @Test
    void theApplicationUserCannotRewriteHistory() {
        capture(10_000, 290);
        for (String table : new String[] {"posting", "journal_entry"}) {
            for (String sql : new String[] {"DELETE FROM " + table, "TRUNCATE " + table + " CASCADE"}) {
                assertThatThrownBy(() -> execute("ledger_app", sql)).hasMessageContaining("permission denied");
            }
        }
        assertThatThrownBy(() -> execute("ledger_app", "UPDATE posting SET amount = 1")).hasMessageContaining("permission denied");
        assertThatThrownBy(() -> execute("ledger_app", "UPDATE journal_entry SET kind = 'X'")).hasMessageContaining("permission denied");
    }

    @Test
    void evenTheOwnerCannotRewriteHistory() {
        capture(10_000, 290);
        assertThatThrownBy(() -> execute("ledger_owner", "UPDATE posting SET amount = 1")).hasMessageContaining("append-only");
        assertThatThrownBy(() -> execute("ledger_owner", "DELETE FROM journal_entry")).hasMessageContaining("append-only");
    }

    @Test
    void theDatabaseRejectsAnUnbalancedEntryAtCommit() {
        capture(10_000, 290);
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> execute("ledger_app", insertEntry(id), insertLine(id, 1, "D", 100), insertLine(id, 2, "C", 99)))
                .hasMessageContaining("is not balanced");
        assertThatThrownBy(() -> execute("ledger_app", insertEntry(id), insertLine(id, 1, "D", 100)))
                .hasMessageContaining("at least 2");
        assertThatThrownBy(() -> execute("ledger_app", insertEntry(id))).hasMessageContaining("at least 2");
    }

    @Test
    void aCommittedEntryIsClosedEvenForBalancedLines() throws SQLException {
        capture(10_000, 290);
        UUID id = UUID.randomUUID();
        execute("ledger_app", insertEntry(id), insertLine(id, 1, "D", 100), insertLine(id, 2, "C", 100));
        assertThatThrownBy(() -> execute("ledger_app", insertLine(id, 3, "D", 5), insertLine(id, 4, "C", 5)))
                .hasMessageContaining("is closed");
    }

    @Test
    void theSameEntryIsBookedOnce() {
        JournalEntry entry = Entries.capture(UUID.randomUUID(), payment, merchant, Currency.TRY, 10_000, 290);
        assertThat(ledger.post(entry)).isTrue();
        assertThat(ledger.post(entry)).isFalse();
        assertThat(ledger.balance(payable)).isEqualTo(9_710);
    }

    @Test
    void theSameReferenceWithOtherContentIsAnError() {
        UUID operation = UUID.randomUUID();
        ledger.post(Entries.capture(operation, payment, merchant, Currency.TRY, 10_000, 290));
        assertThatThrownBy(() -> ledger.post(Entries.capture(operation, payment, merchant, Currency.TRY, 10_001, 290)))
                .isInstanceOf(ReferenceConflictException.class);
    }

    @Test
    void aMerchantCannotSpendMoreThanItHasAndAFailedAttemptLeavesNoTrace() {
        capture(1_000, 0);
        JournalEntry tooMuch = Entries.payout(UUID.randomUUID().toString(), merchant, Currency.TRY, 1_001);
        assertThatThrownBy(() -> ledger.post(tooMuch)).isInstanceOf(InsufficientBalanceException.class);
        assertThat(ledger.balance(payable)).isEqualTo(1_000);
        // The rejected reference is free again: it can be booked once there is money.
        capture(1, 0);
        assertThat(ledger.post(tooMuch)).isTrue();
        assertThat(ledger.balance(payable)).isZero();
    }

    @Test
    void anEntryCanBeReversedOnlyOnce() {
        capture(1_000, 0);
        JournalEntry reserve = Entries.reserveRefund(UUID.randomUUID(), payment, merchant, Currency.TRY, 400);
        ledger.post(reserve);
        ledger.post(reserve.reversal("release-1:" + payment, EntryKind.REFUND_RELEASE));
        assertThat(ledger.balance(payable)).isEqualTo(1_000);
        assertThatThrownBy(() -> ledger.post(reserve.reversal("release-2:" + payment, EntryKind.REFUND_RELEASE)))
                .hasMessageContaining("journal_entry_reverses_key");
    }

    private void capture(long amount, long commission) {
        ledger.post(Entries.capture(UUID.randomUUID(), payment, merchant, Currency.TRY, amount, commission));
    }

    private static String insertEntry(UUID id) {
        return "INSERT INTO journal_entry (id, reference, kind, content_hash) VALUES ('" + id + "', '" + id + "', 'TEST', '')";
    }

    private String insertLine(UUID entry, int line, String direction, long amount) {
        return "INSERT INTO posting VALUES ('" + entry + "', " + line + ", '" + payable.id() + "', '" + direction + "', " + amount + ", 'TRY')";
    }

    /** Runs the statements in one transaction. */
    private static void execute(String user, String... statements) throws SQLException {
        try (Connection c = DriverManager.getConnection(jdbcUrl(), user, user); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            for (String sql : statements) {
                s.execute(sql);
            }
            c.commit();
        }
    }
}
