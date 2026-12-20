package io.pikepayment.ledger.domain;

public class InsufficientBalanceException extends RuntimeException {

    public InsufficientBalanceException(Account account, long available, long requested) {
        super("account " + account.code() + " has " + available + ", requested " + requested);
    }
}
