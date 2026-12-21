package io.pikepayment.simulator;

import java.io.PrintWriter;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** What the provider believes happened. The chaos run compares our books with these. */
@Repository
public class ProviderBooks {

    public record Request(UUID operationRef, UUID businessRef, UUID paymentRef, long amount, String currency,
                          String cardToken, Instant validUntil) {
    }

    public record Result(UUID transactionId, UUID operationRef, boolean approved, String declineCode, Instant processedAt) {
    }

    /** @param duplicates payments or refunds whose money moved more than once */
    public record Audit(long approvedAuthorizations, long approvedCaptures, long capturedAmount, long approvedRefunds,
                        long refundedAmount, long duplicates) {
    }

    private final JdbcTemplate jdbc;

    public ProviderBooks(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Empty if the request has expired: the provider promises never to process it after that moment. */
    public Optional<Result> process(OperationType type, Request r, String declineCode) {
        Instant now = Instant.now();
        if (now.isAfter(r.validUntil())) {
            return Optional.empty();
        }
        Result result = new Result(UUID.randomUUID(), r.operationRef(), declineCode == null, declineCode, now);
        jdbc.update("""
                INSERT INTO provider_transaction (id, operation_ref, business_ref, payment_ref, type, amount, currency,
                    card_token, approved, decline_code, processed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                result.transactionId(), r.operationRef(), r.businessRef(), r.paymentRef(), type.name(), r.amount(),
                r.currency(), r.cardToken(), result.approved(), declineCode, now.atOffset(ZoneOffset.UTC));
        return Optional.of(result);
    }

    public Optional<Result> find(UUID operationRef) {
        return jdbc.query("""
                SELECT id, operation_ref, approved, decline_code, processed_at FROM provider_transaction
                WHERE operation_ref = ? ORDER BY processed_at LIMIT 1""", ProviderBooks::map, operationRef)
                .stream().findFirst();
    }

    public String cardTokenOf(UUID paymentRef) {
        return jdbc.query("SELECT card_token FROM provider_transaction WHERE payment_ref = ? AND type = 'AUTHORIZE' LIMIT 1",
                (rs, n) -> rs.getString(1), paymentRef).stream().findFirst().orElse(null);
    }

    /** One line of the provider's own books. */
    public record Movement(String type, boolean approved, String declineCode, long amount, String currency, Instant processedAt) {
    }

    /** What the provider did for one payment, refunds included, in the order it happened. */
    public List<Movement> movementsOf(UUID paymentRef) {
        return jdbc.query("""
                SELECT type, approved, decline_code, amount, currency, processed_at FROM provider_transaction
                WHERE payment_ref = ? ORDER BY processed_at""",
                (rs, n) -> new Movement(rs.getString(1), rs.getBoolean(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        rs.getTimestamp(6).toInstant()), paymentRef);
    }

    public Audit audit() {
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE type = 'AUTHORIZE'),
                       count(*) FILTER (WHERE type = 'CAPTURE'), coalesce(sum(amount) FILTER (WHERE type = 'CAPTURE'), 0),
                       count(*) FILTER (WHERE type = 'REFUND'), coalesce(sum(amount) FILTER (WHERE type = 'REFUND'), 0),
                       (SELECT count(*) FROM (SELECT 1 FROM provider_transaction WHERE approved
                            GROUP BY type, business_ref HAVING count(*) > 1) d)
                FROM provider_transaction WHERE approved""",
                (rs, n) -> new Audit(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6)));
    }

    /** The file that a provider would send after the end of a day (UTC). Streamed, because a day can be long. */
    @Transactional(readOnly = true)
    public void writeSettlement(LocalDate day, PrintWriter out) {
        OffsetDateTime start = day.atStartOfDay().atOffset(ZoneOffset.UTC);
        long[] lines = {0};
        out.print("HEADER," + day + "\n");
        jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    SELECT id, type, CASE type WHEN 'REFUND' THEN business_ref ELSE operation_ref END, amount, currency
                    FROM provider_transaction WHERE approved AND type IN ('CAPTURE', 'REFUND') AND processed_at >= ? AND processed_at < ?
                    ORDER BY processed_at""");
            statement.setFetchSize(1_000);
            statement.setObject(1, start);
            statement.setObject(2, start.plusDays(1));
            return statement;
        }, rs -> {
            out.print(rs.getString(1) + "," + rs.getString(2) + "," + rs.getString(3) + "," + rs.getLong(4) + "," + rs.getString(5) + "\n");
            lines[0]++;
        });
        out.print("TRAILER," + lines[0] + "\n");
    }

    private static Result map(ResultSet rs, int row) throws SQLException {
        return new Result(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBoolean(3), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class).toInstant());
    }
}
