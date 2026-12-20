package io.pikepayment.payment.store;

import io.pikepayment.payment.domain.RefundStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Refunds have no lock of their own: whoever changes one holds the lock on its payment. */
@Repository
public class RefundStore {

    /** Refunds that count, which is all but the rejected and failed ones. */
    public record Totals(long refunded, long commissionReturned) {
    }

    private static final String REFUND = """
            SELECT id, payment_id, amount, commission_returned, status, status_reason, created_at FROM refund""";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RefundStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Totals totals(UUID paymentId) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(amount), 0)::bigint, coalesce(sum(commission_returned), 0)::bigint FROM refund
                WHERE payment_id = ? AND status NOT IN ('REJECTED', 'FAILED')""",
                (rs, n) -> new Totals(rs.getLong(1), rs.getLong(2)), paymentId);
    }

    /** The check constraint on payment.refunded_amount is the last line of defence against refunding too much. */
    public void insert(Refund r, Instant nextAttempt) {
        jdbc.update("UPDATE payment SET refunded_amount = refunded_amount + ? WHERE id = ?", r.amount(), r.paymentId());
        jdbc.update("""
                INSERT INTO refund (id, payment_id, amount, commission_returned, status, next_attempt_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", r.id(), r.paymentId(), r.amount(), r.commissionReturned(),
                r.status().name(), utc(nextAttempt), utc(r.createdAt()), utc(r.createdAt()));
    }

    public Optional<Refund> find(UUID id) {
        return jdbc.query(REFUND + " WHERE id = ?", RefundStore::map, id).stream().findFirst();
    }

    public List<Refund> ofPayment(UUID paymentId) {
        return jdbc.query(REFUND + " WHERE payment_id = ? ORDER BY created_at", RefundStore::map, paymentId);
    }

    /** A refund that ends without moving money makes its amount refundable again. */
    public void move(Refund refund, RefundStatus target, String reason) {
        if (!refund.status().canMoveTo(target)) {
            throw new IllegalStateException("refund " + refund.id() + " cannot move from " + refund.status() + " to " + target);
        }
        jdbc.update("UPDATE refund SET status = ?, status_reason = ?, updated_at = ?, next_attempt_at = NULL WHERE id = ?",
                target.name(), reason, utc(clock.instant()), refund.id());
        if (target == RefundStatus.REJECTED || target == RefundStatus.FAILED) {
            jdbc.update("UPDATE payment SET refunded_amount = refunded_amount - ? WHERE id = ?", refund.amount(), refund.paymentId());
        }
    }

    /** Takes refunds whose reservation has no recorded answer; the new time keeps other instances away. */
    public List<UUID> claimReserving(int limit, Instant nextAttempt) {
        return jdbc.query("""
                UPDATE refund SET next_attempt_at = ? WHERE id IN (
                    SELECT id FROM refund WHERE status = 'RESERVING' AND next_attempt_at <= ?
                    ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id""", (rs, n) -> rs.getObject(1, UUID.class), utc(nextAttempt), utc(clock.instant()), limit);
    }

    private static Refund map(ResultSet rs, int row) throws SQLException {
        return new Refund(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getLong(4),
                RefundStatus.valueOf(rs.getString(5)), rs.getString(6), rs.getObject(7, OffsetDateTime.class).toInstant());
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
