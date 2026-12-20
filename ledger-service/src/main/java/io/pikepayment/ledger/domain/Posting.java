package io.pikepayment.ledger.domain;

public record Posting(Account account, Direction direction, long amount) {

    public Posting {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive: " + amount);
        }
    }

    public static Posting debit(Account account, long amount) {
        return new Posting(account, Direction.DEBIT, amount);
    }

    public static Posting credit(Account account, long amount) {
        return new Posting(account, Direction.CREDIT, amount);
    }

    /** Effect on the balance of the account: positive on its normal side. */
    public long signedAmount() {
        return direction == account.type().normalSide() ? amount : -amount;
    }
}
