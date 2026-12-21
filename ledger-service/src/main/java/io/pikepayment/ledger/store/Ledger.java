package io.pikepayment.ledger.store;

import io.pikepayment.ledger.LedgerProperties;
import io.pikepayment.ledger.domain.Account;
import io.pikepayment.ledger.domain.InsufficientBalanceException;
import io.pikepayment.ledger.domain.JournalEntry;
import io.pikepayment.ledger.domain.Posting;
import io.pikepayment.ledger.domain.ReferenceConflictException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** The only writer of the ledger. */
@Repository
public class Ledger {

    private final JdbcTemplate jdbc;
    private final int slots;
    private final Set<UUID> knownAccounts = ConcurrentHashMap.newKeySet();

    public Ledger(JdbcTemplate jdbc, LedgerProperties properties) {
        this.jdbc = jdbc;
        this.slots = properties.balanceSlots();
    }

    /**
     * Books an entry once. Booking the same entry again changes nothing.
     *
     * @return true if it was booked now, false if it had been booked before
     */
    @Transactional
    public boolean post(JournalEntry entry) {
        ensureAccounts(entry);

        UUID entryId = UUID.randomUUID();
        byte[] hash = contentHash(entry);
        UUID reverses = entry.reverses() == null ? null : idOf(entry.reverses());
        // If another transaction is inserting the same reference, this statement waits for its outcome.
        int inserted = jdbc.update("""
                INSERT INTO journal_entry (id, reference, kind, payment_id, reverses, content_hash, processed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (reference) DO NOTHING""",
                entryId, entry.reference(), entry.kind().name(), entry.paymentId(), reverses, hash,
                entry.processedAt() == null ? null : entry.processedAt().atOffset(ZoneOffset.UTC));
        if (inserted == 0) {
            byte[] booked = jdbc.queryForObject("SELECT content_hash FROM journal_entry WHERE reference = ?",
                    byte[].class, entry.reference());
            if (!MessageDigest.isEqual(hash, booked)) {
                throw new ReferenceConflictException(entry.reference());
            }
            return false;
        }
        insertPostings(entryId, entry.postings());
        updateBalances(entry.postings());
        return true;
    }

    @Transactional(readOnly = true)
    public record Line(String account, String direction, long amount, String currency) {
    }

    public record BookedEntry(String reference, String kind, Instant createdAt, List<Line> lines) {
    }

    /** Every entry of a payment, oldest first. */
    public List<BookedEntry> entriesOf(UUID paymentId) {
        Map<UUID, BookedEntry> entries = new LinkedHashMap<>();
        jdbc.query("""
                SELECT e.id, e.reference, e.kind, e.created_at, a.type, p.direction, p.amount, p.currency
                FROM journal_entry e JOIN posting p ON p.entry_id = e.id JOIN account a ON a.id = p.account_id
                WHERE e.payment_id = ? ORDER BY e.created_at, e.id, p.line_no""", rs -> {
            UUID id = rs.getObject(1, UUID.class);
            BookedEntry entry = entries.get(id);
            if (entry == null) {
                entry = new BookedEntry(rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(), new ArrayList<>());
                entries.put(id, entry);
            }
            entry.lines().add(new Line(rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8)));
        }, paymentId);
        return List.copyOf(entries.values());
    }

    /** @param amount what the entry did to the wallet: positive for money in, negative for money out */
    public record WalletLine(String reference, String kind, Instant createdAt, long amount, long balanceAfter) {
    }

    /** What the captures of one payment credited to an account. A top-up may move at most this much into a wallet. */
    public long capturedFor(UUID paymentId, Account account) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(p.amount), 0)::bigint FROM posting p JOIN journal_entry e ON e.id = p.entry_id
                WHERE e.payment_id = ? AND e.kind = 'CAPTURE' AND p.account_id = ? AND p.direction = 'C'""",
                Long.class, paymentId, account.id());
    }

    /** The newest entries of one account, each with the balance right after it. */
    public List<WalletLine> history(Account account, int limit) {
        return jdbc.query("""
                SELECT reference, kind, created_at, delta, balance_after FROM (
                    SELECT e.id, e.reference, e.kind, e.created_at,
                           CASE WHEN p.direction = ? THEN p.amount ELSE -p.amount END AS delta,
                           sum(CASE WHEN p.direction = ? THEN p.amount ELSE -p.amount END)
                               OVER (ORDER BY e.created_at, e.id, p.line_no) AS balance_after
                    FROM posting p JOIN journal_entry e ON e.id = p.entry_id
                    WHERE p.account_id = ?) h
                ORDER BY created_at DESC, id DESC LIMIT ?""",
                (rs, n) -> new WalletLine(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getLong(4), rs.getLong(5)),
                account.type().normalSide().code(), account.type().normalSide().code(), account.id(), limit);
    }

    public long balance(Account account) {
        return jdbc.queryForObject("SELECT coalesce(sum(balance), 0)::bigint FROM account_balance WHERE account_id = ?",
                Long.class, account.id());
    }

    private UUID idOf(String reference) {
        return jdbc.queryForObject("SELECT id FROM journal_entry WHERE reference = ?", UUID.class, reference);
    }

    private void insertPostings(UUID entryId, List<Posting> postings) {
        int[] line = {0};
        jdbc.batchUpdate("""
                INSERT INTO posting (entry_id, line_no, account_id, direction, amount, currency)
                VALUES (?, ?, ?, ?, ?, ?)""", postings, postings.size(), (ps, p) -> {
            ps.setObject(1, entryId);
            ps.setInt(2, ++line[0]);
            ps.setObject(3, p.account().id());
            ps.setString(4, p.direction().code());
            ps.setLong(5, p.amount());
            ps.setString(6, p.account().currency().name());
        });
    }

    /** Every transaction takes its row locks in the same order (account, then slot), so they cannot deadlock. */
    private void updateBalances(List<Posting> postings) {
        Map<Account, Long> deltas = new TreeMap<>(Comparator.comparing(Account::code));
        postings.forEach(p -> deltas.merge(p.account(), p.signedAmount(), Math::addExact));
        deltas.forEach((account, delta) -> {
            if (delta < 0 && account.type().neverNegative()) {
                withdraw(account, -delta);
            } else if (delta != 0) {
                add(account, ThreadLocalRandom.current().nextInt(slots), delta);
            }
        });
    }

    /** An increase needs no check, so it locks just one of the slots. */
    private void add(Account account, int slot, long delta) {
        jdbc.update("""
                INSERT INTO account_balance (account_id, slot, balance) VALUES (?, ?, ?)
                ON CONFLICT (account_id, slot) DO UPDATE SET balance = account_balance.balance + excluded.balance""",
                account.id(), slot, delta);
    }

    /** A decrease must see the whole balance, so it locks every slot. A single slot may end up negative; the sum cannot. */
    private void withdraw(Account account, long amount) {
        List<long[]> rows = jdbc.query("""
                SELECT slot, balance FROM account_balance WHERE account_id = ? ORDER BY slot FOR UPDATE""",
                (rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}, account.id());
        long available = rows.stream().mapToLong(r -> r[1]).sum();
        if (available < amount) {
            throw new InsufficientBalanceException(account, available, amount);
        }
        jdbc.update("UPDATE account_balance SET balance = balance - ? WHERE account_id = ? AND slot = ?",
                amount, account.id(), rows.getFirst()[0]);
    }

    /**
     * Runs in the caller's transaction on purpose. A separate transaction would need a second connection
     * while the first one is held, and enough parallel callers would then starve the pool and wait forever.
     * Accounts are created in code order, so two transactions that create the same ones cannot deadlock.
     */
    private void ensureAccounts(JournalEntry entry) {
        List<Account> missing = entry.postings().stream().map(Posting::account).distinct()
                .filter(a -> !knownAccounts.contains(a.id())).sorted(Comparator.comparing(Account::code)).toList();
        if (missing.isEmpty()) {
            return;
        }
        missing.forEach(a -> jdbc.update("""
                INSERT INTO account (id, code, type, merchant_id, currency) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING""",
                a.id(), a.code(), a.type().name(), a.merchantId(), a.currency().name()));
        // Remember them only after the commit: a rollback also removes the accounts.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                missing.forEach(a -> knownAccounts.add(a.id()));
            }
        });
    }

    private static byte[] contentHash(JournalEntry entry) {
        StringBuilder text = new StringBuilder().append(entry.kind()).append('|').append(entry.paymentId())
                .append('|').append(entry.reverses());
        entry.postings().forEach(p -> text.append('|').append(p.account().code()).append(p.direction().code()).append(p.amount()));
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
