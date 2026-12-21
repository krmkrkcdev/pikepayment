package io.pikepayment.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AccountTest {

    private static final UUID MERCHANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    /** Codes and ids are stored. Changing how they are built would cut every account off from its history. */
    @Test
    void codesAndIdsNeverChange() {
        Account platform = Account.platform(AccountType.COMMISSION_REVENUE, Currency.TRY);
        Account merchant = Account.merchant(AccountType.MERCHANT_PAYABLE, MERCHANT, Currency.USD);
        assertThat(platform.code()).isEqualTo("COMMISSION_REVENUE:TRY");
        assertThat(merchant.code()).isEqualTo("MERCHANT_PAYABLE:" + MERCHANT + ":USD");
        assertThat(merchant.id()).isEqualTo(UUID.nameUUIDFromBytes(merchant.code().getBytes()));
        assertThat(List.of(Direction.DEBIT.code(), Direction.CREDIT.code())).containsExactly("D", "C");
    }

    @Test
    void onlyMoneyWeOweSomebodyMustNotGoBelowZero() {
        assertThat(AccountType.values()).filteredOn(AccountType::neverNegative)
                .containsExactlyInAnyOrder(AccountType.MERCHANT_PAYABLE, AccountType.REFUND_RESERVE, AccountType.WALLET);
    }

    @Test
    void aWalletBelongsToOneUser() {
        UUID user = UUID.randomUUID();
        assertThat(Account.wallet(user, Currency.TRY).code()).isEqualTo("WALLET:" + user + ":TRY");
        assertThat(Account.wallet(user, Currency.TRY)).isNotEqualTo(Account.wallet(UUID.randomUUID(), Currency.TRY));
    }

    @Test
    void aMerchantAccountNeedsAMerchantAndAPlatformAccountHasNone() {
        assertThatThrownBy(() -> Account.platform(AccountType.MERCHANT_PAYABLE, Currency.TRY)).hasMessageContaining("needs a merchant");
        assertThatThrownBy(() -> Account.merchant(AccountType.PLATFORM_BANK, MERCHANT, Currency.TRY)).hasMessageContaining("cannot have a merchant");
    }

    @Test
    void aPayoutMovesMoneyFromTheMerchantToOurBank() {
        JournalEntry payout = Entries.payout("p1", MERCHANT, Currency.TRY, 500);
        assertThat(payout.reference()).isEqualTo("payout:p1");
        assertThat(payout.postings()).containsExactly(
                Posting.debit(Account.merchant(AccountType.MERCHANT_PAYABLE, MERCHANT, Currency.TRY), 500),
                Posting.credit(Account.platform(AccountType.PLATFORM_BANK, Currency.TRY), 500));
    }
}
