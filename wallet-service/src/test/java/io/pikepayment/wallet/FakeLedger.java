package io.pikepayment.wallet;

import io.pikepayment.wallet.ledger.LedgerClient;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** A ledger in memory that can lose a request or an answer on purpose. Idempotent by reference, like the real one. */
public class FakeLedger implements LedgerClient {

    public enum Mode {
        ANSWER,
        /** The request never arrives: nothing is booked. */
        LOSE_REQUEST,
        /** The entry is booked, but the answer is lost on the way back. */
        LOSE_ANSWER,
        /** Nothing answers, not even questions. */
        DOWN
    }

    private record Line(UUID account, String reference, String kind, long amount, long balanceAfter, java.time.Instant at) {
    }

    public volatile Mode mode = Mode.ANSWER;
    private final Map<String, String> booked = new HashMap<>();
    private final Map<UUID, Long> balances = new HashMap<>();
    /** What the captures of each payment credited to the wallet merchant. */
    private final Map<UUID, Long> captured = new HashMap<>();
    private final List<Line> lines = new ArrayList<>();
    private final Clock clock;
    public int calls;

    public FakeLedger(Clock clock) {
        this.clock = clock;
    }

    public synchronized void reset() {
        mode = Mode.ANSWER;
        booked.clear();
        balances.clear();
        captured.clear();
        lines.clear();
        calls = 0;
    }

    /** Money from nowhere, for tests that need a wallet with something in it. */
    public synchronized void give(UUID user, long amount) {
        move("gift:" + UUID.randomUUID(), "TOP_UP", null, user, amount);
    }

    /** The payment service booked the capture of a payment to the wallet merchant. */
    public synchronized void capture(UUID paymentId, long amount) {
        captured.put(paymentId, amount);
    }

    public synchronized int entries(String prefix) {
        return (int) booked.keySet().stream().filter(r -> r.startsWith(prefix)).count();
    }

    @Override
    public synchronized Result transfer(UUID transferId, UUID from, UUID to, String currency, long amount) {
        return book("transfer:" + transferId, "TRANSFER", from, to, amount);
    }

    @Override
    public synchronized Result creditTopUp(UUID paymentId, UUID walletMerchant, UUID user, String currency, long amount) {
        if (mode == Mode.ANSWER || mode == Mode.LOSE_ANSWER) {
            if (captured.getOrDefault(paymentId, 0L) < amount) {
                calls++;
                return Result.REFUSED;
            }
        }
        return book("top-up:" + paymentId, "TOP_UP", null, user, amount);
    }

    @Override
    public synchronized Result withdraw(UUID withdrawalId, UUID user, String currency, long amount) {
        return book("withdrawal:" + withdrawalId, "WITHDRAWAL", user, null, amount);
    }

    @Override
    public synchronized Optional<Long> balance(UUID user, String currency) {
        return mode == Mode.DOWN ? Optional.empty() : Optional.of(balances.getOrDefault(user, 0L));
    }

    @Override
    public synchronized Optional<List<Movement>> history(UUID user, String currency, int limit) {
        if (mode == Mode.DOWN) {
            return Optional.empty();
        }
        return Optional.of(lines.reversed().stream().filter(l -> l.account().equals(user)).limit(limit)
                .map(l -> new Movement(l.reference(), l.kind(), l.at(), l.amount(), l.balanceAfter())).toList());
    }

    protected synchronized Result book(String reference, String kind, UUID from, UUID to, long amount) {
        calls++;
        if (mode == Mode.LOSE_REQUEST || mode == Mode.DOWN) {
            return Result.NO_ANSWER;
        }
        String content = from + ">" + to + ":" + amount;
        if (booked.containsKey(reference)) {
            if (!booked.get(reference).equals(content)) {
                throw new IllegalStateException("ledger rejected the request");
            }
        } else {
            if (from != null && balances.getOrDefault(from, 0L) < amount) {
                return Result.REFUSED;
            }
            booked.put(reference, content);
            move(reference, kind, from, to, amount);
        }
        return mode == Mode.LOSE_ANSWER ? Result.NO_ANSWER : Result.DONE;
    }

    private void move(String reference, String kind, UUID from, UUID to, long amount) {
        booked.putIfAbsent(reference, from + ">" + to + ":" + amount);
        if (from != null) {
            long after = balances.merge(from, -amount, Long::sum);
            lines.add(new Line(from, reference, kind, -amount, after, clock.instant()));
        }
        if (to != null) {
            long after = balances.merge(to, amount, Long::sum);
            lines.add(new Line(to, reference, kind, amount, after, clock.instant()));
        }
    }
}
