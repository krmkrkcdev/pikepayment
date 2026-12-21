package io.pikepayment.payment.demo;

import io.pikepayment.payment.demo.ProviderBooksReader.Movement;
import io.pikepayment.payment.domain.PaymentStatus;
import io.pikepayment.payment.domain.RefundStatus;
import io.pikepayment.payment.ledger.LedgerClient.Entry;
import io.pikepayment.payment.ledger.LedgerClient.Line;
import io.pikepayment.payment.store.Payment;
import io.pikepayment.payment.store.Refund;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The promises of the project, checked for one payment by comparing three separate books: ours, the ledger's
 * and the provider's. While the payment is still moving the books may disagree for a moment; that is "waiting",
 * not "failed".
 */
public final class Checks {

    public enum Result { OK, FAILED, WAITING, UNKNOWN }

    /**
     * @param facts the numbers behind the result, so that a page can explain it in its own language
     */
    public record Check(String name, Result result, String detail, Map<String, Object> facts) {
    }

    private static final Set<PaymentStatus> CHARGED = Set.of(PaymentStatus.CAPTURED, PaymentStatus.COMPLETED);
    private static final Set<RefundStatus> REFUNDED = Set.of(RefundStatus.REFUNDED, RefundStatus.COMPLETED);

    private Checks() {
    }

    /** True when nothing about the payment will change by itself any more. */
    public static boolean settled(Payment payment, List<Refund> refunds, boolean operationsOpen) {
        boolean paymentDone = payment.status().next().isEmpty() || payment.status() == PaymentStatus.MANUAL_REVIEW;
        boolean refundsDone = refunds.stream().allMatch(r -> r.status().next().isEmpty() || r.status() == RefundStatus.MANUAL_REVIEW);
        return paymentDone && refundsDone && !operationsOpen;
    }

    public static List<Check> of(Payment payment, List<Refund> refunds, List<Entry> ledger, List<Movement> provider, boolean settled) {
        List<Check> checks = new ArrayList<>();
        Result notYet = settled ? Result.FAILED : Result.WAITING;

        if (provider == null) {
            checks.add(new Check("Charged at most once", Result.UNKNOWN, "the provider did not answer", Map.of()));
        } else {
            long captures = approved(provider, "CAPTURE");
            checks.add(new Check("Charged at most once", captures <= 1 ? Result.OK : Result.FAILED,
                    "the provider took the money " + captures + " time(s)", Map.of("captures", captures)));
        }

        if (ledger == null) {
            checks.add(new Check("Every ledger entry balances", Result.UNKNOWN, "the ledger did not answer", Map.of()));
        } else {
            long unbalanced = ledger.stream().filter(e -> signedSum(e.lines(), null) != 0).count();
            checks.add(new Check("Every ledger entry balances", unbalanced == 0 ? Result.OK : Result.FAILED,
                    ledger.size() + " entries, " + unbalanced + " unbalanced", Map.of("entries", ledger.size(), "unbalanced", unbalanced)));
        }

        if (provider == null) {
            checks.add(new Check("Our record matches the provider", Result.UNKNOWN, "the provider did not answer", Map.of()));
        } else {
            boolean charged = CHARGED.contains(payment.status());
            boolean providerCharged = approved(provider, "CAPTURE") > 0;
            long ourRefunds = refunds.stream().filter(r -> REFUNDED.contains(r.status())).mapToLong(Refund::amount).sum();
            long providerRefunds = approvedAmount(provider, "REFUND");
            boolean same = charged == providerCharged && ourRefunds == providerRefunds;
            checks.add(new Check("Our record matches the provider", same ? Result.OK : notYet,
                    "we say " + (charged ? "charged" : "not charged") + ", refunded " + ourRefunds
                            + "; provider says " + (providerCharged ? "charged" : "not charged") + ", refunded " + providerRefunds,
                    Map.of("weCharged", charged, "weRefunded", ourRefunds, "providerCharged", providerCharged, "providerRefunded", providerRefunds)));
        }

        if (ledger == null || provider == null) {
            checks.add(new Check("The ledger matches the provider", Result.UNKNOWN, "a book did not answer", Map.of()));
        } else {
            long booked = signedSum(ledger.stream().flatMap(e -> e.lines().stream()).toList(), "PROVIDER_RECEIVABLE");
            long moved = approvedAmount(provider, "CAPTURE") - approvedAmount(provider, "REFUND");
            checks.add(new Check("The ledger matches the provider", booked == moved ? Result.OK : notYet,
                    "the ledger expects " + booked + " from the provider; the provider moved " + moved, Map.of("booked", booked, "moved", moved)));
        }
        return checks;
    }

    private static long approved(List<Movement> provider, String type) {
        return provider.stream().filter(m -> m.approved() && m.type().equals(type)).count();
    }

    private static long approvedAmount(List<Movement> provider, String type) {
        return provider.stream().filter(m -> m.approved() && m.type().equals(type)).mapToLong(Movement::amount).sum();
    }

    /** Debits minus credits, of one account or of all of them. */
    private static long signedSum(List<Line> lines, String account) {
        return lines.stream().filter(l -> account == null || l.account().equals(account))
                .mapToLong(l -> l.direction().equals("D") ? l.amount() : -l.amount()).sum();
    }
}
