package io.pikepayment.ledger.domain;

/** The same reference arrived with different content. Retrying cannot help; somebody has to look at it. */
public class ReferenceConflictException extends RuntimeException {

    public ReferenceConflictException(String reference) {
        super("reference " + reference + " was already booked with different content");
    }
}
