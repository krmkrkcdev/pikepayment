package io.pikepayment.payment.domain;

import java.math.BigInteger;

/** All rounding of the system happens here: half up, to one minor unit. */
public final class Commission {

    private Commission() {
    }

    /** Percentage (in basis points) plus a fixed part, never more than the payment itself. */
    public static long of(long amount, int basisPoints, long fixed) {
        return Math.min(amount, Math.addExact(roundedShare(amount, basisPoints, 10_000), fixed));
    }

    /**
     * Commission to give back with a refund. The target is computed on the running total and the parts already
     * given back are subtracted, so rounding errors cannot add up: after a full refund the parts sum to the commission.
     *
     * @param refundedBefore   total of the refunds that count, without this one
     * @param returnedBefore   commission given back with those refunds
     */
    public static long returnedWith(long refund, long amount, long commission, long refundedBefore, long returnedBefore) {
        if (refund <= 0 || refundedBefore + refund > amount) {
            throw new IllegalArgumentException("refund " + refund + " does not fit into " + (amount - refundedBefore));
        }
        long target = roundedShare(commission, refundedBefore + refund, amount);
        return Math.clamp(target - returnedBefore, 0, refund);
    }

    private static long roundedShare(long value, long numerator, long denominator) {
        BigInteger doubled = BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator)).shiftLeft(1)
                .add(BigInteger.valueOf(denominator));
        return doubled.divide(BigInteger.valueOf(denominator).shiftLeft(1)).longValueExact();
    }
}
