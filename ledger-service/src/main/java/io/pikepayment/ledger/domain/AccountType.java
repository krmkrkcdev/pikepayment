package io.pikepayment.ledger.domain;

import static io.pikepayment.ledger.domain.Direction.CREDIT;
import static io.pikepayment.ledger.domain.Direction.DEBIT;

/** The normal side is the side on which the balance of an account grows. */
public enum AccountType {
    /** What the provider owes us for captured payments. */
    PROVIDER_RECEIVABLE(DEBIT, false, false),
    /** Our own bank account, used for payouts. It may go below zero: funding it is out of scope. */
    PLATFORM_BANK(DEBIT, false, false),
    /** What we owe a merchant. Never below zero. */
    MERCHANT_PAYABLE(CREDIT, true, true),
    /** Merchant money set aside for a refund in progress. Never below zero. */
    REFUND_RESERVE(CREDIT, true, true),
    COMMISSION_REVENUE(CREDIT, false, false),
    /** What we owe the user of a wallet; its owner is the user. Never below zero, so nobody spends money they do not have. */
    WALLET(CREDIT, true, true);

    private final Direction normalSide;
    private final boolean perMerchant;
    private final boolean neverNegative;

    AccountType(Direction normalSide, boolean perMerchant, boolean neverNegative) {
        this.normalSide = normalSide;
        this.perMerchant = perMerchant;
        this.neverNegative = neverNegative;
    }

    public Direction normalSide() {
        return normalSide;
    }

    public boolean perMerchant() {
        return perMerchant;
    }

    public boolean neverNegative() {
        return neverNegative;
    }
}
