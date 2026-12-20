package io.pikepayment.ledger.domain;

public enum Direction {
    DEBIT("D"), CREDIT("C");

    private final String code;

    Direction(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public Direction opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
