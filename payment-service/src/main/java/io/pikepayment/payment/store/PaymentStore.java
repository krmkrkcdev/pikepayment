package io.pikepayment.payment.store;

import io.pikepayment.payment.domain.OperationType;
import io.pikepayment.payment.domain.Outcome;
import io.pikepayment.payment.domain.PaymentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL only. Transactions and decisions belong to the callers. */
@Repository
public class PaymentStore {

    /** @param responseStatus null while the first request has not been answered */
    public record IdempotencyRecord(byte[] requestHash, UUID resourceId, Integer responseStatus, String responseBody) {
    }

    private static final String PAYMENT = """
            SELECT id, merchant_id, amount, currency, commission, card_token, auto_capture, status, status_reason,
                   refunded_amount, created_at FROM payment WHERE id = ?""";
    private static final String OPERATION = """
            SELECT o.id, o.payment_id, o.refund_id, o.type, o.attempt, o.amount, p.currency, p.card_token, o.status, o.valid_until,
                   o.checks, o.give_up_at FROM provider_operation o JOIN payment p ON p.id = o.payment_id""";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public PaymentStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** @param webhookUrl null if the merchant does not want webhooks */
    public void insertMerchant(Merchant m, byte[] apiKeyHash, String webhookUrl, byte[] webhookSecret) {
        jdbc.update("""
                INSERT INTO merchant (id, name, api_key_hash, commission_bps, commission_fixed, webhook_url, webhook_secret)
                VALUES (?, ?, ?, ?, ?, ?, ?)""", m.id(), m.name(), apiKeyHash, m.commissionBps(), m.commissionFixed(), webhookUrl, webhookSecret);
    }

    public Optional<Merchant> merchantByKeyHash(byte[] hash) {
        return jdbc.query("SELECT id, name, commission_bps, commission_fixed FROM merchant WHERE api_key_hash = ?",
                (rs, n) -> new Merchant(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getLong(4)),
                (Object) hash).stream().findFirst();
    }

    /** False if the key exists. Waits if another transaction is inserting the same key right now. */
    public boolean claimKey(UUID merchantId, String key, byte[] requestHash, UUID resourceId) {
        return jdbc.update("""
                INSERT INTO idempotency_key (merchant_id, key, request_hash, resource_id, created_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                merchantId, key, requestHash, resourceId, utc(clock.instant())) == 1;
    }

    public IdempotencyRecord key(UUID merchantId, String key) {
        return jdbc.queryForObject("""
                SELECT request_hash, resource_id, response_status, response_body FROM idempotency_key
                WHERE merchant_id = ? AND key = ?""",
                (rs, n) -> new IdempotencyRecord(rs.getBytes(1), rs.getObject(2, UUID.class),
                        rs.getObject(3, Integer.class), rs.getString(4)), merchantId, key);
    }

    public void saveResponse(UUID merchantId, String key, int status, String body) {
        jdbc.update("""
                UPDATE idempotency_key SET response_status = ?, response_body = ?
                WHERE merchant_id = ? AND key = ? AND response_status IS NULL""", status, body, merchantId, key);
    }

    public void insertPayment(Payment p) {
        jdbc.update("""
                INSERT INTO payment (id, merchant_id, amount, currency, commission, card_token, auto_capture, status,
                    created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                p.id(), p.merchantId(), p.amount(), p.currency(), p.commission(), p.cardToken(), p.autoCapture(),
                p.status().name(), utc(p.createdAt()), utc(p.createdAt()));
        insertTransition(p.id(), null, p.status(), null);
    }

    public Optional<Payment> payment(UUID id) {
        return jdbc.query(PAYMENT, PaymentStore::mapPayment, id).stream().findFirst();
    }

    /** Every change of a payment starts here, so concurrent changes queue up instead of overwriting each other. */
    public Payment lockPayment(UUID id) {
        return jdbc.queryForObject(PAYMENT + " FOR UPDATE", PaymentStore::mapPayment, id);
    }

    public void move(Payment payment, PaymentStatus target, String reason) {
        if (!payment.status().canMoveTo(target)) {
            throw new IllegalStateException("payment " + payment.id() + " cannot move from " + payment.status() + " to " + target);
        }
        jdbc.update("UPDATE payment SET status = ?, status_reason = ?, updated_at = ? WHERE id = ?",
                target.name(), reason, utc(clock.instant()), payment.id());
        insertTransition(payment.id(), payment.status(), target, reason);
    }

    private void insertTransition(UUID paymentId, PaymentStatus from, PaymentStatus to, String reason) {
        jdbc.update("INSERT INTO payment_transition (payment_id, from_status, to_status, reason, created_at) VALUES (?, ?, ?, ?, ?)",
                paymentId, from == null ? null : from.name(), to.name(), reason, utc(clock.instant()));
    }

    /** @param refundId null unless the operation is a refund */
    public UUID planOperation(UUID paymentId, UUID refundId, OperationType type, int attempt, long amount) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO provider_operation (id, payment_id, refund_id, type, attempt, amount, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, 'PLANNED', ?)""", id, paymentId, refundId, type.name(), attempt, amount, utc(clock.instant()));
        return id;
    }

    /** Exactly one caller gets the operation, however often it is asked to start. */
    public Optional<Operation> start(UUID operationId, Instant validUntil, Instant firstCheck, Instant giveUpAt) {
        int started = jdbc.update("""
                UPDATE provider_operation SET status = 'IN_FLIGHT', valid_until = ?, next_check_at = ?, give_up_at = ?
                WHERE id = ? AND status = 'PLANNED'""", utc(validUntil), utc(firstCheck), utc(giveUpAt), operationId);
        return started == 1 ? Optional.of(operation(operationId)) : Optional.empty();
    }

    public record Transition(String from, String to, String reason, Instant at) {
    }

    /** What happened to an operation, for people who want to follow a payment. */
    public record OperationTrace(UUID refundId, String type, int attempt, long amount, String status, int checks, String declineCode,
                                 Instant createdAt, Instant processedAt) {
    }

    public List<Transition> transitions(UUID paymentId) {
        return jdbc.query("SELECT from_status, to_status, reason, created_at FROM payment_transition WHERE payment_id = ? ORDER BY id",
                (rs, n) -> new Transition(rs.getString(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant()), paymentId);
    }

    public List<OperationTrace> operationsOf(UUID paymentId) {
        return jdbc.query("""
                SELECT refund_id, type, attempt, amount, status, checks, decline_code, created_at, processed_at
                FROM provider_operation WHERE payment_id = ? ORDER BY created_at""", (rs, n) -> {
            Timestamp processed = rs.getTimestamp(9);
            return new OperationTrace(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getLong(4), rs.getString(5),
                    rs.getInt(6), rs.getString(7), rs.getTimestamp(8).toInstant(), processed == null ? null : processed.toInstant());
        }, paymentId);
    }

    public Operation operation(UUID id) {
        return jdbc.queryForObject(OPERATION + " WHERE o.id = ?", PaymentStore::mapOperation, id);
    }

    public Optional<UUID> paymentOf(UUID operationId) {
        return jdbc.query("SELECT payment_id FROM provider_operation WHERE id = ?",
                (rs, n) -> rs.getObject(1, UUID.class), operationId).stream().findFirst();
    }

    /** An authorization is normally sent by the request that created it; an old one belongs to a process that died. */
    public List<UUID> orphanedAuthorizations(int limit, Instant createdBefore) {
        return jdbc.query("""
                SELECT id FROM provider_operation WHERE status = 'PLANNED' AND type = 'AUTHORIZE' AND created_at < ?
                ORDER BY created_at LIMIT ?""", (rs, n) -> rs.getObject(1, UUID.class), utc(createdBefore), limit);
    }

    /** Takes operations whose answer is overdue. The lease keeps other instances away while we ask the provider. */
    public List<Operation> claimOverdue(int limit, Instant leaseUntil) {
        List<UUID> ids = jdbc.query("""
                UPDATE provider_operation SET next_check_at = ?, checks = checks + 1 WHERE id IN (
                    SELECT id FROM provider_operation WHERE status = 'IN_FLIGHT' AND next_check_at <= ?
                    ORDER BY next_check_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id""", (rs, n) -> rs.getObject(1, UUID.class), utc(leaseUntil), utc(clock.instant()), limit);
        return ids.stream().map(this::operation).toList();
    }

    public void checkAgainAt(UUID operationId, Instant when) {
        jdbc.update("UPDATE provider_operation SET next_check_at = ? WHERE id = ?", utc(when), operationId);
    }

    public void close(UUID operationId, Outcome outcome) {
        switch (outcome) {
            case Outcome.Approved a -> close(operationId, Operation.Status.APPROVED, a.transactionId(), null, a.processedAt());
            case Outcome.Declined d -> close(operationId, Operation.Status.DECLINED, d.transactionId(), d.code(), d.processedAt());
            case Outcome.NeverProcessed n -> close(operationId, Operation.Status.NOT_PROCESSED, null, null, null);
            case Outcome.GaveUp g -> close(operationId, Operation.Status.GAVE_UP, null, null, null);
            case Outcome.Unknown u -> throw new IllegalArgumentException("an unknown outcome closes nothing");
        }
    }

    private void close(UUID id, Operation.Status status, UUID transactionId, String declineCode, Instant processedAt) {
        jdbc.update("""
                UPDATE provider_operation SET status = ?, transaction_id = ?, decline_code = ?, processed_at = ?,
                    next_check_at = NULL WHERE id = ?""", status.name(), transactionId, declineCode, utc(processedAt), id);
    }

    /** Puts abandoned operations of a payment back into the hands of the recovery job. */
    public int reopen(UUID paymentId, Instant giveUpAt) {
        return jdbc.update("""
                UPDATE provider_operation SET status = 'IN_FLIGHT', next_check_at = ?, give_up_at = ?
                WHERE payment_id = ? AND status = 'GAVE_UP'""", utc(clock.instant()), utc(giveUpAt), paymentId);
    }

    private static Payment mapPayment(ResultSet rs, int row) throws SQLException {
        return new Payment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getString(4),
                rs.getLong(5), rs.getString(6), rs.getBoolean(7), PaymentStatus.valueOf(rs.getString(8)), rs.getString(9),
                rs.getLong(10), instant(rs, 11));
    }

    private static Operation mapOperation(ResultSet rs, int row) throws SQLException {
        return new Operation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                OperationType.valueOf(rs.getString(4)), rs.getInt(5), rs.getLong(6), rs.getString(7), rs.getString(8),
                Operation.Status.valueOf(rs.getString(9)), instant(rs, 10), rs.getInt(11), instant(rs, 12));
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
