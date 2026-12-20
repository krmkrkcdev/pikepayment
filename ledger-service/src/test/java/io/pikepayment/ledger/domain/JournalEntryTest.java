package io.pikepayment.ledger.domain;

import static io.pikepayment.ledger.domain.Posting.credit;
import static io.pikepayment.ledger.domain.Posting.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JournalEntryTest {

    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID PAYMENT = UUID.randomUUID();
    private static final Account RECEIVABLE = Account.platform(AccountType.PROVIDER_RECEIVABLE, Currency.TRY);
    private static final Account REVENUE = Account.platform(AccountType.COMMISSION_REVENUE, Currency.TRY);
    private static final Account PAYABLE = Account.merchant(AccountType.MERCHANT_PAYABLE, MERCHANT, Currency.TRY);
    private static final Account RESERVE = Account.merchant(AccountType.REFUND_RESERVE, MERCHANT, Currency.TRY);

    @Test
    void captureSplitsTheAmountBetweenMerchantAndCommission() {
        UUID operation = UUID.randomUUID();
        JournalEntry entry = Entries.capture(operation, PAYMENT, MERCHANT, Currency.TRY, 10_000, 290);

        assertThat(entry.reference()).isEqualTo("capture:" + operation);
        assertThat(entry.postings()).containsExactly(debit(RECEIVABLE, 10_000), credit(PAYABLE, 9_710), credit(REVENUE, 290));
    }

    @Test
    void linesWithZeroAmountAreLeftOut() {
        assertThat(Entries.capture(UUID.randomUUID(), PAYMENT, MERCHANT, Currency.TRY, 100, 0).postings())
                .containsExactly(debit(RECEIVABLE, 100), credit(PAYABLE, 100));
        assertThat(Entries.capture(UUID.randomUUID(), PAYMENT, MERCHANT, Currency.TRY, 100, 100).postings())
                .containsExactly(debit(RECEIVABLE, 100), credit(REVENUE, 100));
    }

    @Test
    void refundIsPaidFromTheReserveAndTheReturnedCommission() {
        assertThat(Entries.refund(UUID.randomUUID(), PAYMENT, MERCHANT, Currency.TRY, 5_000, 145).postings())
                .containsExactly(debit(RESERVE, 4_855), debit(REVENUE, 145), credit(RECEIVABLE, 5_000));
    }

    @Test
    void reversalSwapsTheSidesAndPointsToTheOriginal() {
        JournalEntry reserve = Entries.reserveRefund(UUID.randomUUID(), PAYMENT, MERCHANT, Currency.TRY, 500);
        JournalEntry release = reserve.reversal("release", EntryKind.REFUND_RELEASE);

        assertThat(release.postings()).containsExactly(credit(PAYABLE, 500), debit(RESERVE, 500));
        assertThat(release.reverses()).isEqualTo(reserve.reference());
    }

    @Test
    void signedAmountGrowsOnTheNormalSide() {
        assertThat(debit(RECEIVABLE, 7).signedAmount()).isEqualTo(7);
        assertThat(credit(RECEIVABLE, 7).signedAmount()).isEqualTo(-7);
        assertThat(credit(PAYABLE, 7).signedAmount()).isEqualTo(7);
        assertThat(debit(PAYABLE, 7).signedAmount()).isEqualTo(-7);
    }

    @Test
    void unbalancedEntriesCannotBeBuilt() {
        assertThatThrownBy(() -> entry(debit(RECEIVABLE, 100), credit(PAYABLE, 99))).hasMessageContaining("not balanced");
        assertThatThrownBy(() -> entry(debit(RECEIVABLE, 100))).hasMessageContaining("two lines");
        // Equal totals in two currencies are still two unbalanced books.
        Account dollars = Account.merchant(AccountType.MERCHANT_PAYABLE, MERCHANT, Currency.USD);
        assertThatThrownBy(() -> entry(debit(RECEIVABLE, 100), credit(dollars, 100))).hasMessageContaining("not balanced");
    }

    @Test
    void invalidAmountsAndAccountsAreRejected() {
        assertThatThrownBy(() -> debit(RECEIVABLE, 0)).hasMessageContaining("positive");
        assertThatThrownBy(() -> Account.platform(AccountType.MERCHANT_PAYABLE, Currency.TRY)).hasMessageContaining("needs");
        assertThatThrownBy(() -> Account.merchant(AccountType.PLATFORM_BANK, MERCHANT, Currency.TRY)).hasMessageContaining("cannot have");
        assertThatThrownBy(() -> Entries.capture(UUID.randomUUID(), PAYMENT, MERCHANT, Currency.TRY, 100, 101)).hasMessageContaining("commission");
        assertThatThrownBy(() -> Entries.refund(UUID.randomUUID(), PAYMENT, MERCHANT, Currency.TRY, 100, -1)).hasMessageContaining("commission");
    }

    private static JournalEntry entry(Posting... postings) {
        return JournalEntry.of("test", EntryKind.CAPTURE, PAYMENT, List.of(postings));
    }
}
