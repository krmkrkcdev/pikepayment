package io.pikepayment.simulator;

/** Everything that can go wrong between us and a payment provider. */
public enum Fault {
    NONE,
    /** A clear "no". Not a technical fault. */
    DECLINE,
    /** The request never reaches the provider's books, and no answer comes. */
    LOST_REQUEST,
    /** The money moved, but the answer is lost. The most dangerous one. */
    LOST_RESPONSE,
    /** No answer now; the provider does the work a few seconds later. */
    LATE_PROCESSING,
    /** 5xx, nothing happened. */
    ERROR_BEFORE,
    /** 5xx, although the money moved. Looks exactly like ERROR_BEFORE from outside. */
    ERROR_AFTER,
    /** A normal answer, followed by the same result twice as a callback. */
    DUPLICATE_RESPONSE
}
