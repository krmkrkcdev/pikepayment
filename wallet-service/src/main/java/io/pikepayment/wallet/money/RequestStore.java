package io.pikepayment.wallet.money;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RequestStore {

    private static final String COLUMNS = """
            id, type, user_id, counterparty_id, amount, currency, note, idempotency_key, fingerprint, status, reason,
            attempts, next_attempt_at, created_at, updated_at, card_token, payment_id""";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RequestStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** @return false if the user already sent a request with this key; nothing is written then */
    public boolean insert(MoneyRequest r) {
        return jdbc.update("""
                INSERT INTO money_request (id, type, user_id, counterparty_id, amount, currency, note, idempotency_key, fingerprint,
                                           status, attempts, next_attempt_at, created_at, updated_at, card_token)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, idempotency_key) DO NOTHING""",
                r.id(), r.type().name(), r.userId(), r.counterpartyId(), r.amount(), r.currency(), r.note(), r.idempotencyKey(),
                r.fingerprint(), r.attempts(), ts(r.nextAttemptAt()), ts(r.createdAt()), ts(r.updatedAt()), r.cardToken()) == 1;
    }

    public Optional<MoneyRequest> get(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM money_request WHERE id = ?", RequestStore::map, id).stream().findFirst();
    }

    public Optional<MoneyRequest> byKey(UUID userId, String key) {
        return jdbc.query("SELECT " + COLUMNS + " FROM money_request WHERE user_id = ? AND idempotency_key = ?",
                RequestStore::map, userId, key).stream().findFirst();
    }

    public Optional<MoneyRequest> byPayment(UUID paymentId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM money_request WHERE payment_id = ?", RequestStore::map, paymentId).stream().findFirst();
    }

    /** Set once: the payment service gives the same payment for the same key, so it cannot change. */
    public void setPayment(UUID id, UUID paymentId) {
        jdbc.update("UPDATE money_request SET payment_id = ? WHERE id = ? AND payment_id IS NULL", paymentId, id);
    }

    /** What a user sent and what was sent to them, newest first. */
    public List<MoneyRequest> recentOf(UUID userId, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM money_request WHERE user_id = ? OR counterparty_id = ? ORDER BY created_at DESC, id LIMIT ?",
                RequestStore::map, userId, userId, limit);
    }

    /** Only a pending request can be decided, and only once: a late retry cannot overwrite the result. */
    public boolean finish(UUID id, MoneyRequest.Status status, String reason) {
        return jdbc.update("""
                UPDATE money_request SET status = ?, reason = ?, next_attempt_at = NULL, updated_at = ?
                WHERE id = ? AND status = 'PENDING'""", status.name(), reason, ts(clock.instant()), id) == 1;
    }

    public void retryAt(UUID id, Instant when, String reason) {
        jdbc.update("UPDATE money_request SET next_attempt_at = ?, reason = ?, updated_at = ? WHERE id = ? AND status = 'PENDING'",
                ts(when), reason, ts(clock.instant()), id);
    }

    /** Takes pending requests that are due. The lease keeps other instances away while we ask the ledger. */
    public List<MoneyRequest> claimDue(int limit, Instant leaseUntil) {
        List<UUID> ids = jdbc.query("""
                UPDATE money_request SET next_attempt_at = ?, attempts = attempts + 1 WHERE id IN (
                    SELECT id FROM money_request WHERE status = 'PENDING' AND next_attempt_at <= ?
                    ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id""", (rs, n) -> rs.getObject(1, UUID.class), ts(leaseUntil), ts(clock.instant()), limit);
        return ids.stream().map(id -> get(id).orElseThrow()).toList();
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static MoneyRequest map(ResultSet rs, int n) throws SQLException {
        return new MoneyRequest(rs.getObject("id", UUID.class), MoneyRequest.Type.valueOf(rs.getString("type")),
                rs.getObject("user_id", UUID.class), rs.getObject("counterparty_id", UUID.class), rs.getLong("amount"),
                rs.getString("currency"), rs.getString("note"), rs.getString("idempotency_key"), rs.getString("fingerprint"),
                MoneyRequest.Status.valueOf(rs.getString("status")), rs.getString("reason"), rs.getInt("attempts"),
                instant(rs, "next_attempt_at"), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getString("card_token"),
                rs.getObject("payment_id", UUID.class));
    }
}
