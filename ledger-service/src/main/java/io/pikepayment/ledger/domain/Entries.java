package io.pikepayment.ledger.domain;

import static io.pikepayment.ledger.domain.AccountType.COMMISSION_REVENUE;
import static io.pikepayment.ledger.domain.AccountType.MERCHANT_PAYABLE;
import static io.pikepayment.ledger.domain.AccountType.PLATFORM_BANK;
import static io.pikepayment.ledger.domain.AccountType.PROVIDER_RECEIVABLE;
import static io.pikepayment.ledger.domain.AccountType.REFUND_RESERVE;
import static io.pikepayment.ledger.domain.Posting.credit;
import static io.pikepayment.ledger.domain.Posting.debit;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The accounting rules: which business event touches which accounts. */
public final class Entries {

    private Entries() {
    }

    /** The provider owes us the full amount; the merchant gets it minus our commission. */
    public static JournalEntry capture(UUID operationId, UUID paymentId, UUID merchantId, Currency currency,
                                       long amount, long commission) {
        requireCommission(amount, commission);
        List<Posting> lines = new ArrayList<>();
        lines.add(debit(Account.platform(PROVIDER_RECEIVABLE, currency), amount));
        addIfPositive(lines, Account.merchant(MERCHANT_PAYABLE, merchantId, currency), Direction.CREDIT, amount - commission);
        addIfPositive(lines, Account.platform(COMMISSION_REVENUE, currency), Direction.CREDIT, commission);
        return JournalEntry.of("capture:" + operationId, EntryKind.CAPTURE, paymentId, lines);
    }

    /** Sets the merchant's share of a refund aside before the provider is asked to send money back. */
    public static JournalEntry reserveRefund(UUID refundId, UUID paymentId, UUID merchantId, Currency currency,
                                             long merchantShare) {
        return JournalEntry.of("refund-reserve:" + refundId, EntryKind.REFUND_RESERVATION, paymentId, List.of(
                debit(Account.merchant(MERCHANT_PAYABLE, merchantId, currency), merchantShare),
                credit(Account.merchant(REFUND_RESERVE, merchantId, currency), merchantShare)));
    }

    /** The provider sent the money back: the reserve and the returned commission pay for it. */
    public static JournalEntry refund(UUID refundId, UUID paymentId, UUID merchantId, Currency currency,
                                      long amount, long commission) {
        requireCommission(amount, commission);
        List<Posting> lines = new ArrayList<>();
        addIfPositive(lines, Account.merchant(REFUND_RESERVE, merchantId, currency), Direction.DEBIT, amount - commission);
        addIfPositive(lines, Account.platform(COMMISSION_REVENUE, currency), Direction.DEBIT, commission);
        lines.add(credit(Account.platform(PROVIDER_RECEIVABLE, currency), amount));
        return JournalEntry.of("refund:" + refundId, EntryKind.REFUND, paymentId, lines);
    }

    public static JournalEntry payout(String payoutId, UUID merchantId, Currency currency, long amount) {
        return JournalEntry.of("payout:" + payoutId, EntryKind.PAYOUT, null, List.of(
                debit(Account.merchant(MERCHANT_PAYABLE, merchantId, currency), amount),
                credit(Account.platform(PLATFORM_BANK, currency), amount)));
    }

    /**
     * A card payment to the wallet merchant has been captured: its money moves from what we owe the wallet merchant
     * into the user's wallet. Belongs to the payment, so it shows up next to the capture.
     */
    public static JournalEntry topUp(UUID paymentId, UUID walletMerchantId, UUID userId, Currency currency, long amount) {
        return JournalEntry.of("top-up:" + paymentId, EntryKind.TOP_UP, paymentId, List.of(
                debit(Account.merchant(MERCHANT_PAYABLE, walletMerchantId, currency), amount),
                credit(Account.wallet(userId, currency), amount)));
    }

    /** From one wallet to another. The sender's wallet cannot go below zero. */
    public static JournalEntry transfer(UUID transferId, UUID fromUser, UUID toUser, Currency currency, long amount) {
        if (fromUser.equals(toUser)) {
            throw new IllegalArgumentException("a transfer needs two different wallets");
        }
        return JournalEntry.of("transfer:" + transferId, EntryKind.TRANSFER, null, List.of(
                debit(Account.wallet(fromUser, currency), amount),
                credit(Account.wallet(toUser, currency), amount)));
    }

    /** The user takes money out to their bank: it leaves through our bank account. */
    public static JournalEntry withdrawal(UUID withdrawalId, UUID userId, Currency currency, long amount) {
        return JournalEntry.of("withdrawal:" + withdrawalId, EntryKind.WITHDRAWAL, null, List.of(
                debit(Account.wallet(userId, currency), amount),
                credit(Account.platform(PLATFORM_BANK, currency), amount)));
    }

    private static void requireCommission(long amount, long commission) {
        if (commission < 0 || commission > amount) {
            throw new IllegalArgumentException("commission " + commission + " is not within 0.." + amount);
        }
    }

    private static void addIfPositive(List<Posting> lines, Account account, Direction direction, long amount) {
        if (amount > 0) {
            lines.add(new Posting(account, direction, amount));
        }
    }
}
