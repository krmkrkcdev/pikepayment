package io.pikepayment.ledger.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One business event as balanced lines. An instance that exists is balanced: the constructor
 * refuses anything else, and the database checks the same rule again at commit.
 *
 * @param reference idempotency key of the event, for example {@code capture:<operation id>}
 * @param reverses  reference of the entry that this one cancels, or null
 * @param processedAt when the provider moved the money, or null if it was not involved
 */
public record JournalEntry(String reference, EntryKind kind, UUID paymentId, String reverses, Instant processedAt, List<Posting> postings) {

    public JournalEntry {
        postings = List.copyOf(postings);
        if (postings.size() < 2) {
            throw new IllegalArgumentException("an entry needs at least two lines");
        }
        Map<Currency, Long> difference = new EnumMap<>(Currency.class);
        for (Posting p : postings) {
            long signed = p.direction() == Direction.DEBIT ? p.amount() : -p.amount();
            difference.merge(p.account().currency(), signed, Math::addExact);
        }
        if (difference.values().stream().anyMatch(d -> d != 0)) {
            throw new IllegalArgumentException("entry " + reference + " is not balanced: " + difference);
        }
    }

    public static JournalEntry of(String reference, EntryKind kind, UUID paymentId, List<Posting> postings) {
        return new JournalEntry(reference, kind, paymentId, null, null, postings);
    }

    public JournalEntry processedAt(Instant time) {
        return new JournalEntry(reference, kind, paymentId, reverses, time, postings);
    }

    /** The same lines with the sides swapped. This is the only way to correct the ledger. */
    public JournalEntry reversal(String reversalReference, EntryKind reversalKind) {
        List<Posting> swapped = new ArrayList<>();
        for (Posting p : postings) {
            swapped.add(new Posting(p.account(), p.direction().opposite(), p.amount()));
        }
        return new JournalEntry(reversalReference, reversalKind, paymentId, reference, null, swapped);
    }
}
